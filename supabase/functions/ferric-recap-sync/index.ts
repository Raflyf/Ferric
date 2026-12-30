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
const JAM_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const ALLOWED_REACTIONS = new Set(["love", "fire", "vibe", "wow", "cry", "replay"]);

class DbReadError extends Error {
  constructor(message = "Database read failed") {
    super(message);
    this.name = "DbReadError";
  }
}

function isMissingRpcError(err: { code?: string; message?: string } | null | undefined): boolean {
  if (!err) return false;
  if (err.code === "PGRST202" || err.code === "42883") return true;
  const msg = String(err.message ?? "").toLowerCase();
  return msg.includes("could not find the function") || msg.includes("does not exist");
}

function generateGroupId(): string {
  const bytes = new Uint8Array(8);
  crypto.getRandomValues(bytes);
  let hex = "";
  for (let i = 0; i < bytes.length; i++) hex += bytes[i].toString(16).padStart(2, "0");
  return `grp_${hex}`;
}

function formatReactions(
  raw: unknown,
  viewerAccount: string,
  viewerHandle: string,
): Array<{ key: string; count: number; reacted_by_me: boolean }> {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return [];
  const obj = raw as Record<string, unknown>;
  const out: Array<{ key: string; count: number; reacted_by_me: boolean }> = [];
  for (const [k, v] of Object.entries(obj)) {
    if (!ALLOWED_REACTIONS.has(k) || !Array.isArray(v)) continue;
    const entries = v.filter((x): x is string => typeof x === "string" && x.length > 0);
    if (entries.length === 0) continue;
    out.push({
      key: k,
      count: entries.length,
      reacted_by_me:
        (viewerAccount.length > 0 && entries.includes(viewerAccount)) ||
        (viewerHandle.length > 0 && entries.includes(viewerHandle)),
    });
  }
  return out;
}

function formatMessagePreview(m: Record<string, unknown>): string {
  const body = String(m.body ?? "").trim();
  if (body) return body.slice(0, 96);
  const track = String(m.track_title ?? "").trim();
  if (track) return `Song: ${track}`.slice(0, 96);
  const pl = String(m.playlist_title ?? "").trim();
  if (pl) return `Playlist: ${pl}`.slice(0, 96);
  const jam = String(m.jam_room_code ?? "").trim();
  if (jam.length === 6) return `Jam Invite: ${jam}`;
  const blendH = String(m.blend_friend_handle ?? "").trim();
  if (blendH) return `Blend (${Number(m.blend_score ?? 0)}%) with @${blendH}`.slice(0, 96);
  return "New message";
}

function isBlockedHostOrIp(hostname: string): boolean {
  const h = hostname.trim().toLowerCase().replace(/^\[|\]$/g, "").replace(/\.+$/, "");
  if (!h || h === "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) {
    return true;
  }
  if (h.includes(":")) {
    if (
      h === "::1" ||
      h === "::" ||
      h.startsWith("::") ||
      /^f[cdef][0-9a-f]{2}:/.test(h) ||
      h.startsWith("64:ff9b:") ||
      h.startsWith("2001:db8:") ||
      h.startsWith("2001:0:") ||
      h.startsWith("2001::") ||
      h.startsWith("2002:") ||
      h.startsWith("100::")
    ) {
      return true;
    }
    return false;
  }
  if (!h.includes(".")) return true;
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(h);
  if (m) {
    const a = Number(m[1]);
    const b = Number(m[2]);
    const c = Number(m[3]);
    const d = Number(m[4]);
    if (a > 255 || b > 255 || c > 255 || d > 255) return true;
    if (a === 0 || a === 10 || a === 127 || a >= 224) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    if (a === 192 && b === 0 && (c === 0 || c === 2)) return true;
    if (a === 198 && (b === 18 || b === 19)) return true;
    if (a === 198 && b === 51 && c === 100) return true;
    if (a === 203 && b === 0 && c === 113) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
  }
  return false;
}

function sanitizeHttpsUrl(raw: unknown, maxLen = 512): string {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim();
  if (!trimmed.startsWith("https://") || trimmed.length > maxLen) return "";
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:" || parsed.username || parsed.password) return "";
    if (parsed.port && parsed.port !== "443") return "";
    if (isBlockedHostOrIp(parsed.hostname)) return "";
    const out = parsed.toString();
    return out.length <= maxLen ? out : "";
  } catch {
    return "";
  }
}

function isTrustedAvatarUrl(url: string): boolean {
  if (!url) return true;
  try {
    const h = new URL(url).hostname.trim().toLowerCase().replace(/\.+$/, "");
    return (
      h === "i.scdn.co" ||
      h === "mosaic.scdn.co" ||
      h.endsWith(".scdn.co") ||
      h === "platform-lookaside.fbsbx.com" ||
      h === "lookaside.fbsbx.com" ||
      h.endsWith(".fbcdn.net") ||
      h.endsWith(".googleusercontent.com") ||
      h.endsWith(".ggpht.com") ||
      h.endsWith(".ytimg.com")
    );
  } catch {
    return false;
  }
}

function clampIntMs(raw: unknown, maxMs = 86_400_000): number {
  const n = Number(raw ?? 0);
  if (!Number.isFinite(n) || n <= 0) return 0;
  return Math.floor(Math.min(n, maxMs));
}

async function readBoundedBodyText(req: Request, maxBytes: number): Promise<string | null> {
  if (!req.body) return "";
  const reader = req.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value) continue;
      total += value.byteLength;
      if (total > maxBytes) {
        try {
          await reader.cancel();
        } catch {
          // ignore
        }
        return null;
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  const merged = new Uint8Array(total);
  let offset = 0;
  for (const c of chunks) {
    merged.set(c, offset);
    offset += c.byteLength;
  }
  return decoder.decode(merged);
}

function extractClientIp(req: Request): string {
  const cf = req.headers.get("cf-connecting-ip")?.trim();
  if (cf) return cf;
  const xff = req.headers.get("x-forwarded-for");
  if (xff) {
    const parts = xff.split(",").map((s) => s.trim()).filter(Boolean);
    if (parts.length > 0) return parts[parts.length - 1];
  }
  return req.headers.get("x-real-ip")?.trim() || "unknown";
}

function sanitizeHandle(raw: unknown): string {
  if (typeof raw !== "string") return "";
  return raw.trim().toLowerCase().replace(/^@+/, "").replace(/[^a-z0-9_]/g, "").slice(0, 24);
}

function sanitizeSpotifyUserId(raw: unknown): string {
  if (typeof raw !== "string") return "";
  let s = raw.trim();
  const userMarker = "/user/";
  const idx = s.toLowerCase().indexOf(userMarker);
  if (idx >= 0) {
    s = s.slice(idx + userMarker.length);
  } else if (s.toLowerCase().startsWith("spotify:user:")) {
    s = s.slice("spotify:user:".length);
  }
  s = s.split(/[/?#]/)[0]?.trim() ?? "";
  return s.replace(/[^A-Za-z0-9._-]/g, "").slice(0, 64);
}

function generateJamCode(): string {
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  let out = "";
  for (let i = 0; i < 6; i++) {
    out += JAM_ALPHABET[bytes[i] % JAM_ALPHABET.length];
  }
  return out;
}

async function defaultHandleFor(ownerAccount: string): Promise<string> {
  // CSPRNG suffix so default handles cannot be offline-reversed to emails or Spotify IDs.
  const bytes = new Uint8Array(4);
  crypto.getRandomValues(bytes);
  let hex = "";
  for (let i = 0; i < 4; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  const rawBase = ownerAccount.includes(":") ? ownerAccount.split(":").slice(1).join("_") : ownerAccount;
  if (ownerAccount.startsWith("guest:") || ownerAccount.startsWith("ytm:") || rawBase.includes("@")) {
    return `ferric_${hex}`;
  }
  const cleaned = rawBase.toLowerCase().replace(/[^a-z0-9_]/g, "").slice(0, 14);
  if (cleaned.length >= 3) {
    return `${cleaned}_${hex.slice(0, 4)}`.slice(0, 24);
  }
  return `ferric_${hex}`;
}

const PRESENCE_ONLINE_TTL_MS = 150_000;
const PRESENCE_PLAYING_TTL_MS = PRESENCE_ONLINE_TTL_MS;

interface VerifiedIdentity {
  ownerAccount: string;
  displayName?: string;
  preferredHandle?: string;
  avatarUrl?: string;
}

function deriveAuthProvider(ownerAccount: string): "spotify" | "ytm" | "guest" {
  if (ownerAccount.startsWith("spotify:")) return "spotify";
  if (ownerAccount.startsWith("ytm:")) return "ytm";
  return "guest";
}

function deriveCleanHandleBase(preferred: string | undefined): string {
  if (!preferred) return "";
  const cleaned = preferred
    .trim()
    .replace(/^@+/, "")
    .toLowerCase()
    .replace(/[\s.-]+/g, "_")
    .replace(/[^a-z0-9_]/g, "")
    .replace(/_+/g, "_")
    .replace(/^_+|_+$/g, "")
    .slice(0, 20);
  return cleaned.length >= 3 ? cleaned : "";
}

function isAutoGeneratedDisplayName(name: string, ownerAccount: string): boolean {
  const trimmed = name.trim();
  if (!trimmed || trimmed === "Ferric Listener") return true;
  if (ownerAccount.startsWith("spotify:")) {
    const rawId = ownerAccount.slice("spotify:".length).trim();
    // Only auto-upgrade opaque random Spotify IDs (>= 18 chars); never overwrite short user-chosen names.
    if (rawId.length >= 18 && trimmed.toLowerCase() === rawId.toLowerCase()) return true;
  }
  return false;
}

async function isAutoGeneratedHandle(handle: string, ownerAccount: string): Promise<boolean> {
  const h = handle.trim().toLowerCase();
  if (!h) return true;
  if (/^ferric_[a-f0-9]{6,}(_\d{3})?$/.test(h)) return true;
  const rawBase = ownerAccount.includes(":") ? ownerAccount.split(":").slice(1).join("_") : ownerAccount;
  if (!ownerAccount.startsWith("guest:") && !ownerAccount.startsWith("ytm:") && !rawBase.includes("@")) {
    const cleaned = rawBase.toLowerCase().replace(/[^a-z0-9_]/g, "").slice(0, 14);
    if (cleaned.length >= 3 && h.startsWith(`${cleaned}_`)) {
      const suffix = h.slice(cleaned.length + 1);
      if (/^[a-f0-9]{4}(_\d{3})?$/.test(suffix)) {
        return true;
      }
    }
  }
  return false;
}

async function ensureSocialProfile(
  admin: ReturnType<typeof createClient>,
  ownerAccount: string,
  identityHint?: Partial<VerifiedIdentity>,
): Promise<Record<string, unknown>> {
  const { data: existing, error: existingErr } = await admin
    .from("ferric_profiles")
    .select("*")
    .eq("owner_account", ownerAccount)
    .maybeSingle();
  if (existingErr) throw new DbReadError("Profile lookup failed");
  if (existing) return existing as Record<string, unknown>;

  const hintedName = (identityHint?.displayName ?? "").trim().slice(0, 64);
  const hintedHandleBase = deriveCleanHandleBase(identityHint?.preferredHandle || hintedName);
  const hintedAvatar = sanitizeHttpsUrl(identityHint?.avatarUrl);
  const fallbackHandle = await defaultHandleFor(ownerAccount);
  const baseHandle = hintedHandleBase || fallbackHandle;
  const rawSuffix = ownerAccount.split(":").slice(1).join(":");
  const defaultName = hintedName ||
    (ownerAccount.startsWith("guest:") || ownerAccount.startsWith("ytm:") || rawSuffix.includes("@")
      ? "Ferric Listener"
      : (rawSuffix.slice(0, 32) || "Ferric Listener"));

  for (let attempt = 0; attempt < 5; attempt++) {
    const suffix = attempt === 0
      ? ""
      : attempt === 1
      ? `_${fallbackHandle.slice(-4).replace(/[^a-z0-9]/g, "0")}`
      : `_${Math.floor(Math.random() * 900 + 100)}`;
    const candidate = `${baseHandle.slice(0, 24 - suffix.length)}${suffix}`;
    const { data: inserted, error } = await admin
      .from("ferric_profiles")
      .insert({
        owner_account: ownerAccount,
        handle: candidate,
        display_name: defaultName,
        bio: "",
        avatar_url: hintedAvatar,
        spotify_user_id: ownerAccount.startsWith("spotify:") ? ownerAccount.slice(8).slice(0, 64) : "",
        is_public: true,
        share_activity: true,
      })
      .select("*")
      .maybeSingle();
    if (!error && inserted) return inserted as Record<string, unknown>;
    if (error && error.code !== "23505" && !String(error.message ?? "").toLowerCase().includes("unique")) {
      throw new DbReadError("Profile creation failed");
    }
  }
  const { data: fallback, error: fallbackErr } = await admin
    .from("ferric_profiles")
    .select("*")
    .eq("owner_account", ownerAccount)
    .maybeSingle();
  if (fallbackErr || !fallback) throw new DbReadError("Profile initialization failed");
  return fallback as Record<string, unknown>;
}

async function syncVerifiedProfileIdentity(
  admin: ReturnType<typeof createClient>,
  identity: VerifiedIdentity,
): Promise<void> {
  const existing = await ensureSocialProfile(admin, identity.ownerAccount, identity);
  const nextName = (identity.displayName ?? "").trim().slice(0, 64);
  const nextAvatar = sanitizeHttpsUrl(identity.avatarUrl);
  const updates: Record<string, unknown> = {};

  if (nextName && isAutoGeneratedDisplayName(String(existing.display_name ?? ""), identity.ownerAccount)) {
    updates.display_name = nextName;
  }
  if (nextAvatar && !String(existing.avatar_url ?? "").trim()) {
    updates.avatar_url = nextAvatar;
  }

  const desiredHandleBase = deriveCleanHandleBase(identity.preferredHandle || nextName);
  const shouldUpgradeHandle =
    Boolean(desiredHandleBase) &&
    (await isAutoGeneratedHandle(String(existing.handle ?? ""), identity.ownerAccount)) &&
    !(
      identity.ownerAccount.startsWith("spotify:") &&
      desiredHandleBase === identity.ownerAccount.slice("spotify:".length).toLowerCase().replace(/[^a-z0-9_]/g, "").slice(0, 20)
    );

  if (shouldUpgradeHandle) {
    const fallbackSuffix = (await sha256Hex(`ferric-handle-v1:${identity.ownerAccount}`)).slice(0, 4);
    for (let attempt = 0; attempt < 4; attempt++) {
      const suffix = attempt === 0
        ? ""
        : attempt === 1
        ? `_${fallbackSuffix}`
        : `_${Math.floor(Math.random() * 900 + 100)}`;
      const candidate = `${desiredHandleBase.slice(0, 24 - suffix.length)}${suffix}`;
      const { error } = await admin
        .from("ferric_profiles")
        .update({
          ...updates,
          handle: candidate,
          updated_at: new Date().toISOString(),
        })
        .eq("owner_account", identity.ownerAccount);
      if (!error) return;
      if (error.code !== "23505" && !String(error.message ?? "").toLowerCase().includes("unique")) {
        break;
      }
    }
  }

  if (Object.keys(updates).length > 0) {
    await admin
      .from("ferric_profiles")
      .update({
        ...updates,
        updated_at: new Date().toISOString(),
      })
      .eq("owner_account", identity.ownerAccount);
  }
}

function unescapeHtmlEntities(raw: string): string {
  return raw
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, "\"")
    .replace(/&#39;|&#x27;/gi, "'")
    .replace(/&#(\d+);/g, (_m, n) => {
      const code = Number(n);
      return Number.isFinite(code) && code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : "";
    })
    .replace(/&#x([0-9a-f]+);/gi, (_m, h) => {
      const code = parseInt(h, 16);
      return Number.isFinite(code) && code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : "";
    });
}

async function fetchPublicSpotifyProfileMeta(
  spotifyUserId: string,
): Promise<{ displayName: string; avatarUrl: string } | null> {
  const cleanId = sanitizeSpotifyUserId(spotifyUserId);
  if (!cleanId) return null;
  try {
    const resp = await fetch(`https://open.spotify.com/user/${encodeURIComponent(cleanId)}`, {
      headers: {
        "User-Agent": SPOTIFY_WEB_UA,
        Accept: "text/html,application/xhtml+xml",
      },
      signal: AbortSignal.timeout(4000),
    });
    if (!resp.ok) return null;
    const html = (await resp.text()).slice(0, 65_536);
    const titleMatch =
      /<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']/i.exec(html) ??
      /<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:title["']/i.exec(html);
    const imgMatch =
      /<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']/i.exec(html) ??
      /<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:image["']/i.exec(html);
    const rawTitle = titleMatch?.[1] ? unescapeHtmlEntities(titleMatch[1]).trim() : "";
    const cleanedTitle = rawTitle.replace(/\s*[-|–—]\s*Spotify\s*$/i, "").trim();
    const lowTitle = cleanedTitle.toLowerCase();
    const isGenericSpotifyTitle =
      !cleanedTitle ||
      lowTitle === "spotify" ||
      lowTitle === cleanId.toLowerCase() ||
      lowTitle.includes("web player") ||
      lowTitle.includes("log in") ||
      lowTitle.includes("sign up") ||
      lowTitle.includes("page not found") ||
      lowTitle.includes("something went wrong");
    const displayName = isGenericSpotifyTitle ? "" : cleanedTitle.slice(0, 64);
    const rawImg = imgMatch?.[1] ? unescapeHtmlEntities(imgMatch[1]).trim() : "";
    const avatarUrl = sanitizeHttpsUrl(rawImg);
    if (!displayName && !avatarUrl) return null;
    return { displayName, avatarUrl };
  } catch {
    return null;
  }
}

async function retireGuestSocialAccount(
  admin: ReturnType<typeof createClient>,
  guestOwner: string,
  targetOwner: string,
): Promise<number> {
  if (!guestOwner.startsWith("guest:")) return 0;
  if (!targetOwner.startsWith("spotify:") && !targetOwner.startsWith("ytm:")) return 0;

  let migratedHistory = 0;
  try {
    const { data: migrated } = await admin.rpc("ferric_claim_guest_history", {
      p_guest_owner: guestOwner,
      p_target_owner: targetOwner,
    });
    migratedHistory = Number(migrated ?? 0);
  } catch {
    // Non-fatal: history migration is idempotent.
  }

  const { data: guestProfile } = await admin
    .from("ferric_profiles")
    .select("*")
    .eq("owner_account", guestOwner)
    .maybeSingle();
  if (!guestProfile) {
    await admin.from("ferric_presence").delete().eq("owner_account", guestOwner);
    return migratedHistory;
  }

  const targetProfile = await ensureSocialProfile(admin, targetOwner);
  // Prefer single-transaction PostgreSQL RPC (atomic rollback on any failure); fall back cleanly
  // only if migration 20261230000100 has not been applied yet.
  const { error: retireRpcErr } = await admin.rpc("ferric_retire_guest_social_account", {
    p_guest_owner: guestOwner,
    p_target_owner: targetOwner,
  });
  if (!retireRpcErr) {
    return migratedHistory;
  }
  if (!isMissingRpcError(retireRpcErr)) {
    return migratedHistory;
  }

  const guestBio = String(guestProfile.bio ?? "").trim();
  const targetBio = String(targetProfile.bio ?? "").trim();
  if (guestBio && !targetBio) {
    await admin
      .from("ferric_profiles")
      .update({ bio: guestBio, updated_at: new Date().toISOString() })
      .eq("owner_account", targetOwner);
  }

  // Migrate ALL guest-authored social state safely before deleting guest profile
  // (every step checks `{ error }` so transient failures NEVER trigger ON DELETE CASCADE data loss).
  const nowIso = new Date().toISOString();
  const { error: plErr } = await admin
    .from("ferric_shared_playlists")
    .update({ owner_account: targetOwner, updated_at: nowIso })
    .eq("owner_account", guestOwner);
  if (plErr) return migratedHistory;

  const [{ data: outFollows, error: outFErr }, { data: inFollows, error: inFErr }] = await Promise.all([
    admin.from("ferric_follows").select("followee_account").eq("follower_account", guestOwner),
    admin.from("ferric_follows").select("follower_account").eq("followee_account", guestOwner),
  ]);
  if (outFErr || inFErr) return migratedHistory;
  const outRows = (outFollows ?? [])
    .map((r: Record<string, unknown>) => String(r.followee_account ?? ""))
    .filter((f) => f && f !== targetOwner && f !== guestOwner)
    .map((f) => ({ follower_account: targetOwner, followee_account: f }));
  if (outRows.length > 0) {
    const { error } = await admin
      .from("ferric_follows")
      .upsert(outRows, { onConflict: "follower_account,followee_account", ignoreDuplicates: true });
    if (error) return migratedHistory;
  }
  const inRows = (inFollows ?? [])
    .map((r: Record<string, unknown>) => String(r.follower_account ?? ""))
    .filter((f) => f && f !== targetOwner && f !== guestOwner)
    .map((f) => ({ follower_account: f, followee_account: targetOwner }));
  if (inRows.length > 0) {
    const { error } = await admin
      .from("ferric_follows")
      .upsert(inRows, { onConflict: "follower_account,followee_account", ignoreDuplicates: true });
    if (error) return migratedHistory;
  }

  // Migrate DMs (delete any self-messages between guest & target first so CHECK sender <> recipient holds)
  const { error: selfMsg1Err } = await admin
    .from("ferric_messages")
    .delete()
    .eq("sender_account", guestOwner)
    .eq("recipient_account", targetOwner);
  const { error: selfMsg2Err } = await admin
    .from("ferric_messages")
    .delete()
    .eq("sender_account", targetOwner)
    .eq("recipient_account", guestOwner);
  if (selfMsg1Err || selfMsg2Err) return migratedHistory;
  const { error: msgSendErr } = await admin
    .from("ferric_messages")
    .update({ sender_account: targetOwner })
    .eq("sender_account", guestOwner);
  const { error: msgRecvErr } = await admin
    .from("ferric_messages")
    .update({ recipient_account: targetOwner })
    .eq("recipient_account", guestOwner);
  if (msgSendErr || msgRecvErr) return migratedHistory;

  // Migrate DM thread metadata
  const [{ data: ownerThreads, error: otErr }, { data: peerThreads, error: ptErr }] = await Promise.all([
    admin.from("ferric_dm_threads").select("peer_account, status, last_read_at, updated_at").eq("owner_account", guestOwner),
    admin.from("ferric_dm_threads").select("owner_account, status, last_read_at, updated_at").eq("peer_account", guestOwner),
  ]);
  if (otErr || ptErr) return migratedHistory;
  const ownerThreadRows = (ownerThreads ?? [])
    .filter((r: Record<string, unknown>) => {
      const peer = String(r.peer_account ?? "");
      return peer && peer !== targetOwner && peer !== guestOwner;
    })
    .map((r: Record<string, unknown>) => ({
      owner_account: targetOwner,
      peer_account: String(r.peer_account),
      status: String(r.status ?? "accepted"),
      last_read_at: String(r.last_read_at ?? "1970-01-01T00:00:00Z"),
      updated_at: String(r.updated_at ?? nowIso),
    }));
  if (ownerThreadRows.length > 0) {
    const { error } = await admin
      .from("ferric_dm_threads")
      .upsert(ownerThreadRows, { onConflict: "owner_account,peer_account", ignoreDuplicates: true });
    if (error) return migratedHistory;
  }
  const peerThreadRows = (peerThreads ?? [])
    .filter((r: Record<string, unknown>) => {
      const own = String(r.owner_account ?? "");
      return own && own !== targetOwner && own !== guestOwner;
    })
    .map((r: Record<string, unknown>) => ({
      owner_account: String(r.owner_account),
      peer_account: targetOwner,
      status: String(r.status ?? "accepted"),
      last_read_at: String(r.last_read_at ?? "1970-01-01T00:00:00Z"),
      updated_at: String(r.updated_at ?? nowIso),
    }));
  if (peerThreadRows.length > 0) {
    const { error } = await admin
      .from("ferric_dm_threads")
      .upsert(peerThreadRows, { onConflict: "owner_account,peer_account", ignoreDuplicates: true });
    if (error) return migratedHistory;
  }

  // Migrate group chats, group memberships, and group messages
  const { error: grpCreateErr } = await admin
    .from("ferric_chat_groups")
    .update({ creator_account: targetOwner, updated_at: nowIso })
    .eq("creator_account", guestOwner);
  if (grpCreateErr) return migratedHistory;
  const { data: grpMembers, error: grpMemReadErr } = await admin
    .from("ferric_chat_group_members")
    .select("group_id, last_read_at, joined_at")
    .eq("member_account", guestOwner);
  if (grpMemReadErr) return migratedHistory;
  const grpMemberRows = (grpMembers ?? [])
    .map((r: Record<string, unknown>) => ({
      group_id: String(r.group_id ?? ""),
      member_account: targetOwner,
      last_read_at: String(r.last_read_at ?? "1970-01-01T00:00:00Z"),
      joined_at: String(r.joined_at ?? nowIso),
    }))
    .filter((r) => r.group_id.length > 0);
  if (grpMemberRows.length > 0) {
    const { error } = await admin
      .from("ferric_chat_group_members")
      .upsert(grpMemberRows, { onConflict: "group_id,member_account", ignoreDuplicates: true });
    if (error) return migratedHistory;
  }
  const { error: grpMsgErr } = await admin
    .from("ferric_group_messages")
    .update({ sender_account: targetOwner })
    .eq("sender_account", guestOwner);
  if (grpMsgErr) return migratedHistory;

  // Migrate Jam host/memberships and saved playlists
  const { error: jamHostErr } = await admin
    .from("ferric_jam_rooms")
    .update({ host_account: targetOwner, updated_at: nowIso })
    .eq("host_account", guestOwner);
  if (jamHostErr) return migratedHistory;
  const { data: jamMembers, error: jamMemReadErr } = await admin
    .from("ferric_jam_members")
    .select("room_code, joined_at, last_seen_at")
    .eq("member_account", guestOwner);
  if (jamMemReadErr) return migratedHistory;
  const jamMemberRows = (jamMembers ?? [])
    .map((r: Record<string, unknown>) => ({
      room_code: String(r.room_code ?? ""),
      member_account: targetOwner,
      joined_at: String(r.joined_at ?? nowIso),
      last_seen_at: String(r.last_seen_at ?? nowIso),
    }))
    .filter((r) => r.room_code.length > 0);
  if (jamMemberRows.length > 0) {
    const { error } = await admin
      .from("ferric_jam_members")
      .upsert(jamMemberRows, { onConflict: "room_code,member_account", ignoreDuplicates: true });
    if (error) return migratedHistory;
  }
  const { data: plSaves, error: plSavesReadErr } = await admin
    .from("ferric_playlist_saves")
    .select("playlist_id, saved_at")
    .eq("saver_account", guestOwner);
  if (plSavesReadErr) {
    const code = String(plSavesReadErr.code ?? "");
    if (code !== "42P01" && code !== "PGRST205") {
      return migratedHistory;
    }
  } else if (plSaves && plSaves.length > 0) {
    const saveRows = (plSaves as Array<Record<string, unknown>>)
      .map((r) => ({
        playlist_id: String(r.playlist_id ?? ""),
        saver_account: targetOwner,
        saved_at: String(r.saved_at ?? nowIso),
      }))
      .filter((r) => r.playlist_id.length > 0);
    if (saveRows.length > 0) {
      const { error } = await admin
        .from("ferric_playlist_saves")
        .upsert(saveRows, { onConflict: "playlist_id,saver_account", ignoreDuplicates: true });
      if (error) return migratedHistory;
    }
  }

  // All guest data migrated cleanly -> retire obsolete guest profile & presence
  await admin.from("ferric_presence").delete().eq("owner_account", guestOwner);
  await admin.from("ferric_profiles").delete().eq("owner_account", guestOwner);
  return migratedHistory;
}

async function opaquePublicAccountId(
  ownerAccount: string,
  hmacKey: CryptoKey,
): Promise<string> {
  const sig = new Uint8Array(
    await crypto.subtle.sign("HMAC", hmacKey, encoder.encode(`ferric-pub-id-v2:${ownerAccount}`)),
  );
  let hex = "";
  for (let i = 0; i < 8; i++) {
    hex += sig[i].toString(16).padStart(2, "0");
  }
  return `usr_${hex}`;
}

async function isBlockedBetween(
  admin: ReturnType<typeof createClient>,
  accountA: string,
  accountB: string,
): Promise<boolean> {
  if (!accountA || !accountB || accountA === accountB) return false;
  const pgQuote = (v: string) => `"${v.replace(/["\\]/g, "")}"`;
  const qA = pgQuote(accountA);
  const qB = pgQuote(accountB);
  const { data, error } = await admin
    .from("ferric_dm_threads")
    .select("status")
    .eq("status", "blocked")
    .or(
      `and(owner_account.eq.${qA},peer_account.eq.${qB}),and(owner_account.eq.${qB},peer_account.eq.${qA})`,
    )
    .limit(1);
  if (error) throw new DbReadError("Block check failed");
  return Array.isArray(data) && data.length > 0;
}

async function loadBlockedPeersForCandidates(
  admin: ReturnType<typeof createClient>,
  viewerAccount: string,
  candidateAccounts: string[],
): Promise<Set<string>> {
  const candidates = [...new Set(candidateAccounts.filter((c) => c && c !== viewerAccount))];
  if (candidates.length === 0) return new Set<string>();
  const [{ data: byMe, error: errMe }, { data: byPeer, error: errPeer }] = await Promise.all([
    admin
      .from("ferric_dm_threads")
      .select("peer_account")
      .eq("owner_account", viewerAccount)
      .eq("status", "blocked")
      .in("peer_account", candidates),
    admin
      .from("ferric_dm_threads")
      .select("owner_account")
      .eq("peer_account", viewerAccount)
      .eq("status", "blocked")
      .in("owner_account", candidates),
  ]);
  if (errMe || errPeer) throw new DbReadError("Block list read failed");
  const set = new Set<string>();
  for (const row of (byMe ?? []) as Array<Record<string, unknown>>) {
    const p = String(row.peer_account ?? "");
    if (p) set.add(p);
  }
  for (const row of (byPeer ?? []) as Array<Record<string, unknown>>) {
    const o = String(row.owner_account ?? "");
    if (o) set.add(o);
  }
  return set;
}

async function hydrateProfilesBatch(
  admin: ReturnType<typeof createClient>,
  rows: Array<Record<string, unknown>>,
  viewerAccount: string,
  hmacKey: CryptoKey,
) {
  if (rows.length === 0) return [];
  const targetIds = [...new Set(rows.map((r) => String(r.owner_account ?? "")).filter(Boolean))];
  if (targetIds.length === 0) return [];
  const shareableIds = rows
    .filter((r) => r.is_public !== false)
    .map((r) => String(r.owner_account ?? ""))
    .filter(Boolean);

  const [
    { data: countRows, error: countErr },
    { data: viewerOutRows, error: viewerOutErr },
    { data: viewerInRows, error: viewerInErr },
    { data: presRows, error: presErr },
    blockedSet,
  ] = await Promise.all([
    admin.rpc("ferric_follow_counts", { p_accounts: targetIds }),
    admin
      .from("ferric_follows")
      .select("followee_account")
      .eq("follower_account", viewerAccount)
      .in("followee_account", targetIds)
      .limit(Math.max(targetIds.length, 1)),
    admin
      .from("ferric_follows")
      .select("follower_account")
      .eq("followee_account", viewerAccount)
      .in("follower_account", targetIds)
      .limit(Math.max(targetIds.length, 1)),
    shareableIds.length > 0
      ? admin.from("ferric_presence").select("*").in("owner_account", shareableIds)
      : Promise.resolve({ data: [], error: null }),
    loadBlockedPeersForCandidates(admin, viewerAccount, targetIds),
  ]);
  if (viewerOutErr || viewerInErr || presErr) {
    throw new DbReadError("Profile hydration failed");
  }

  const followerCounts = new Map<string, number>();
  const followingCounts = new Map<string, number>();
  if (!countErr && Array.isArray(countRows)) {
    for (const row of countRows as Array<Record<string, unknown>>) {
      const acc = String(row.account_key ?? "");
      if (!acc) continue;
      followerCounts.set(acc, Number(row.followers_count ?? 0));
      followingCounts.set(acc, Number(row.following_count ?? 0));
    }
  } else if (isMissingRpcError(countErr)) {
    const [{ data: inEdges, error: inErr }, { data: outEdges, error: outErr }] = await Promise.all([
      admin.from("ferric_follows").select("followee_account").in("followee_account", targetIds).limit(5000),
      admin.from("ferric_follows").select("follower_account").in("follower_account", targetIds).limit(5000),
    ]);
    if (inErr || outErr) throw new DbReadError("Follow count read failed");
    for (const e of (inEdges ?? []) as Array<Record<string, unknown>>) {
      const t = String(e.followee_account ?? "");
      if (t) followerCounts.set(t, (followerCounts.get(t) ?? 0) + 1);
    }
    for (const e of (outEdges ?? []) as Array<Record<string, unknown>>) {
      const f = String(e.follower_account ?? "");
      if (f) followingCounts.set(f, (followingCounts.get(f) ?? 0) + 1);
    }
  } else {
    throw new DbReadError("Follow count RPC failed");
  }
  const viewerFollows = new Set<string>();
  const followsViewer = new Set<string>();
  for (const e of (viewerOutRows ?? []) as Array<Record<string, unknown>>) {
    const t = String(e.followee_account ?? "");
    if (t) viewerFollows.add(t);
  }
  for (const e of (viewerInRows ?? []) as Array<Record<string, unknown>>) {
    const f = String(e.follower_account ?? "");
    if (f) followsViewer.add(f);
  }
  const presMap = new Map<string, Record<string, unknown>>();
  for (const pr of (presRows ?? []) as Array<Record<string, unknown>>) {
    const acc = String(pr.owner_account ?? "");
    if (acc) presMap.set(acc, pr);
  }

  const nowMs = Date.now();
  return Promise.all(
    rows.map(async (row) => {
      const target = String(row.owner_account ?? "");
      const isSelf = target === viewerAccount;
      const isBlocked = !isSelf && blockedSet.has(target);
      const privUntilMs = row.private_session_until ? new Date(String(row.private_session_until)).getTime() : 0;
      const inPrivateSession = privUntilMs > nowMs;
      const canShowOnline = !isBlocked && !inPrivateSession && row.is_public !== false;
      const canShareActivity = canShowOnline && row.share_activity !== false;
      const presRec = canShowOnline ? presMap.get(target) ?? null : null;
      const presUpdatedMs = presRec?.updated_at ? new Date(String(presRec.updated_at)).getTime() : 0;
      const presAgeMs = presUpdatedMs > 0 ? Math.max(0, nowMs - presUpdatedMs) : Number.POSITIVE_INFINITY;
      const isOnline = presRec !== null && presAgeMs <= PRESENCE_ONLINE_TTL_MS;
      const rawTitle = canShareActivity && presRec?.title ? String(presRec.title).trim() : "";
      const nowPlayingActive = canShareActivity && isOnline && Boolean(presRec?.is_playing) && rawTitle.length > 0;
      const isFollowing = !isSelf && !isBlocked && viewerFollows.has(target);
      const followsYou = !isSelf && !isBlocked && followsViewer.has(target);
      const publicOwnerId = isSelf ? target : await opaquePublicAccountId(target, hmacKey);
      return {
        _raw_owner_account: target,
        _is_blocked: isBlocked,
        owner_account: publicOwnerId,
        handle: String(row.handle ?? ""),
        display_name: String(row.display_name ?? ""),
        bio: String(row.bio ?? ""),
        avatar_url: row.avatar_url ? String(row.avatar_url) : null,
        spotify_user_id: row.spotify_user_id ? String(row.spotify_user_id) : null,
        auth_provider: deriveAuthProvider(target),
        is_public: row.is_public !== false,
        share_activity: row.share_activity !== false,
        private_session_active: isSelf ? inPrivateSession : false,
        followers_count: followerCounts.get(target) ?? 0,
        following_count: followingCounts.get(target) ?? 0,
        is_following: isFollowing,
        follows_you: followsYou,
        is_friend: isFollowing && followsYou,
        is_self: isSelf,
        is_online: isOnline,
        now_playing_title: nowPlayingActive ? rawTitle : null,
        now_playing_artist: nowPlayingActive && presRec?.artist ? String(presRec.artist) : null,
        now_playing_track_id: nowPlayingActive && presRec?.track_id ? String(presRec.track_id) : null,
        now_playing_thumbnail_url: nowPlayingActive && presRec?.thumbnail_url ? String(presRec.thumbnail_url) : null,
        now_playing_active: nowPlayingActive,
        presence_updated_at: presUpdatedMs > 0 ? Math.floor(presUpdatedMs / 1000) : 0,
      };
    }),
  );
}

function stripInternalProfileFields<T extends Record<string, unknown>>(p: T): Record<string, unknown> {
  const { _raw_owner_account: _a, _is_blocked: _b, ...clean } = p;
  return clean;
}

async function hydrateProfileSummary(
  admin: ReturnType<typeof createClient>,
  row: Record<string, unknown>,
  viewerAccount: string,
  hmacKey: CryptoKey,
) {
  const [hydrated] = await hydrateProfilesBatch(admin, [row], viewerAccount, hmacKey);
  if (!hydrated) {
    const target = String(row.owner_account ?? "");
    const isSelf = target === viewerAccount;
    return {
      owner_account: isSelf ? target : (target ? await opaquePublicAccountId(target, hmacKey) : ""),
      handle: String(row.handle ?? ""),
      display_name: String(row.display_name ?? ""),
      bio: String(row.bio ?? ""),
      avatar_url: row.avatar_url ? String(row.avatar_url) : null,
      spotify_user_id: row.spotify_user_id ? String(row.spotify_user_id) : null,
      auth_provider: deriveAuthProvider(target),
      is_public: row.is_public !== false,
      share_activity: row.share_activity !== false,
      private_session_active: false,
      followers_count: 0,
      following_count: 0,
      is_following: false,
      follows_you: false,
      is_friend: false,
      is_self: isSelf,
      is_online: false,
      now_playing_title: null,
      now_playing_artist: null,
      now_playing_track_id: null,
      now_playing_thumbnail_url: null,
      now_playing_active: false,
      presence_updated_at: 0,
    };
  }
  return stripInternalProfileFields(hydrated);
}

function sanitizePlaylistTracks(raw: unknown): Array<Record<string, unknown>> {
  if (!Array.isArray(raw)) return [];
  const out: Array<Record<string, unknown>> = [];
  for (const item of raw.slice(0, 250)) {
    if (!item || typeof item !== "object") continue;
    const rec = item as Record<string, unknown>;
    const trackId = typeof rec.track_id === "string" ? rec.track_id.trim().slice(0, 256) : "";
    const title = typeof rec.title === "string" ? rec.title.trim().slice(0, 256) : "";
    const artist = typeof rec.artist === "string" ? rec.artist.trim().slice(0, 256) : "";
    if (!trackId || !title) continue;
    out.push({
      track_id: trackId,
      title,
      artist,
      album: typeof rec.album === "string" ? rec.album.trim().slice(0, 256) : "",
      duration_ms: clampIntMs(rec.duration_ms),
      thumbnail_url: sanitizeHttpsUrl(rec.thumbnail_url) || null,
      youtube_video_id: typeof rec.youtube_video_id === "string" ? rec.youtube_video_id.trim().slice(0, 32) : null,
      spotify_id: typeof rec.spotify_id === "string" ? rec.spotify_id.trim().slice(0, 64) : null,
    });
  }
  return out;
}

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

function findHeaderFieldRawText(val: unknown, field: string): string | null {
  if (!val || typeof val !== "object") return null;
  if (Array.isArray(val)) {
    for (const child of val) {
      const found = findHeaderFieldRawText(child, field);
      if (found) return found;
    }
    return null;
  }
  const map = val as Record<string, unknown>;
  if (map.activeAccountHeaderRenderer && typeof map.activeAccountHeaderRenderer === "object") {
    const hdr = map.activeAccountHeaderRenderer as Record<string, unknown>;
    const txt = extractRunsText(hdr[field]);
    if (txt) return txt;
  }
  for (const child of Object.values(map)) {
    const found = findHeaderFieldRawText(child, field);
    if (found) return found;
  }
  return null;
}

function findHeaderFieldText(val: unknown, field: string): string | null {
  const raw = findHeaderFieldRawText(val, field);
  return raw ? raw.toLowerCase() : null;
}

function findHeaderAvatarUrl(val: unknown): string {
  if (!val || typeof val !== "object") return "";
  if (Array.isArray(val)) {
    for (const child of val) {
      const found = findHeaderAvatarUrl(child);
      if (found) return found;
    }
    return "";
  }
  const map = val as Record<string, unknown>;
  if (map.activeAccountHeaderRenderer && typeof map.activeAccountHeaderRenderer === "object") {
    const hdr = map.activeAccountHeaderRenderer as Record<string, unknown>;
    const photo = hdr.accountPhoto as Record<string, unknown> | undefined;
    const thumbs = Array.isArray(photo?.thumbnails) ? photo.thumbnails : [];
    for (let i = thumbs.length - 1; i >= 0; i--) {
      const t = thumbs[i] as Record<string, unknown> | undefined;
      const clean = sanitizeHttpsUrl(t?.url);
      if (clean) return clean;
    }
  }
  for (const child of Object.values(map)) {
    const found = findHeaderAvatarUrl(child);
    if (found) return found;
  }
  return "";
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

const SPOTIFY_WEB_UA =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";
const SPOTIFY_WEB_CLIENT_ID = "d8a5ed958d274c2e8ee717e6a4b0971d";
const SPOTIFY_WEB_CLIENT_VERSION = "1.2.58.0.g00000000";
const HASH_PROFILE_ATTRIBUTES =
  "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0";
let cachedSpotifyClientToken: { token: string; expiresAtMs: number } | null = null;

async function fetchSpotifyClientToken(): Promise<string | null> {
  if (cachedSpotifyClientToken && Date.now() < cachedSpotifyClientToken.expiresAtMs) {
    return cachedSpotifyClientToken.token;
  }
  try {
    const devBytes = new Uint8Array(12);
    crypto.getRandomValues(devBytes);
    let devHex = "";
    for (let i = 0; i < devBytes.length; i++) {
      devHex += devBytes[i].toString(16).padStart(2, "0");
    }
    const resp = await fetch("https://clienttoken.spotify.com/v1/clienttoken", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Accept: "application/json",
        Origin: "https://open.spotify.com",
        Referer: "https://open.spotify.com/",
        "User-Agent": SPOTIFY_WEB_UA,
      },
      body: JSON.stringify({
        client_data: {
          client_version: SPOTIFY_WEB_CLIENT_VERSION,
          client_id: SPOTIFY_WEB_CLIENT_ID,
          js_sdk_data: {
            device_brand: "unknown",
            device_model: "unknown",
            os: "windows",
            os_version: "NT 10.0",
            device_id: `ferric-${devHex}`,
            device_type: "computer",
          },
        },
      }),
      signal: AbortSignal.timeout(6000),
    });
    if (!resp.ok) return null;
    const data = await resp.json();
    const token = typeof data?.granted_token?.token === "string"
      ? data.granted_token.token.trim()
      : "";
    if (!token) return null;
    const refreshSecs = Number(data?.granted_token?.refresh_after_seconds ?? 3600);
    cachedSpotifyClientToken = {
      token,
      expiresAtMs: Date.now() + Math.max(60, refreshSecs - 60) * 1000,
    };
    return token;
  } catch {
    return null;
  }
}

async function verifySpotifyIdentity(accessToken: string): Promise<VerifiedIdentity | null> {
  const clean = accessToken.trim();
  if (clean.length < 16 || clean.length > 4096) return null;
  const clientToken = await fetchSpotifyClientToken();
  const baseHeaders: Record<string, string> = {
    Authorization: `Bearer ${clean}`,
    Accept: "application/json",
    Origin: "https://open.spotify.com",
    Referer: "https://open.spotify.com/",
    "User-Agent": SPOTIFY_WEB_UA,
  };
  if (clientToken) baseHeaders["client-token"] = clientToken;

  // Primary: Spotify Web API /v1/me
  try {
    const resp = await fetch("https://api.spotify.com/v1/me", {
      headers: baseHeaders,
      signal: AbortSignal.timeout(8000),
    });
    if (resp.ok) {
      const data = await resp.json();
      const id = typeof data?.id === "string" ? data.id.trim().toLowerCase() : "";
      if (id) {
        const displayName = typeof data?.display_name === "string" ? data.display_name.trim() : "";
        const avatarUrl = Array.isArray(data?.images) && data.images.length > 0
          ? sanitizeHttpsUrl(data.images[0]?.url)
          : "";
        return {
          ownerAccount: `spotify:${id}`,
          displayName,
          preferredHandle: displayName,
          avatarUrl,
        };
      }
    }
  } catch {
    // Fall through to Pathfinder check for web-session tokens.
  }

  // Fallback: Spotify Pathfinder profileAttributes (exact hash & WebPlayer headers used by Ferric)
  for (let attempt = 0; attempt < 2; attempt++) {
    try {
      const headers: Record<string, string> = {
        ...baseHeaders,
        "Content-Type": "application/json;charset=UTF-8",
        "app-platform": "WebPlayer",
      };
      if (attempt === 1) {
        cachedSpotifyClientToken = null;
        const freshCt = await fetchSpotifyClientToken();
        if (freshCt) {
          headers["client-token"] = freshCt;
        } else {
          delete headers["client-token"];
        }
      }
      const resp = await fetch("https://api-partner.spotify.com/pathfinder/v2/query", {
        method: "POST",
        headers,
        body: JSON.stringify({
          operationName: "profileAttributes",
          variables: {},
          extensions: {
            persistedQuery: {
              version: 1,
              sha256Hash: HASH_PROFILE_ATTRIBUTES,
            },
          },
        }),
        signal: AbortSignal.timeout(8000),
      });
      if (resp.status === 403 && attempt === 0) {
        continue;
      }
      if (resp.ok) {
        const data = await resp.json();
        const prof = data?.data?.me?.profile;
        const displayName = typeof prof?.name === "string" ? prof.name.trim() : "";
        const avatarSources = Array.isArray(prof?.avatar?.sources) ? prof.avatar.sources : [];
        const avatarUrl = avatarSources.length > 0
          ? sanitizeHttpsUrl(avatarSources[avatarSources.length - 1]?.url ?? avatarSources[0]?.url)
          : "";
        const username = prof?.username;
        if (typeof username === "string" && username.trim()) {
          return {
            ownerAccount: `spotify:${username.trim().toLowerCase()}`,
            displayName,
            preferredHandle: displayName,
            avatarUrl,
          };
        }
        const uri = prof?.uri;
        if (typeof uri === "string" && uri.trim().startsWith("spotify:user:")) {
          const uid = uri.trim().slice("spotify:user:".length).trim().toLowerCase();
          if (uid) {
            return {
              ownerAccount: `spotify:${uid}`,
              displayName,
              preferredHandle: displayName,
              avatarUrl,
            };
          }
        }
      }
      break;
    } catch {
      return null;
    }
  }
  return null;
}

async function verifyYtmIdentity(cookie: string, sapisid: string): Promise<VerifiedIdentity | null> {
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
    if (!id) return null;
    const displayName = findHeaderFieldRawText(root, "accountName") ?? "";
    const channelHandle = findHeaderFieldRawText(root, "channelHandle") ?? "";
    const avatarUrl = findHeaderAvatarUrl(root);
    return {
      ownerAccount: `ytm:${id}`,
      displayName,
      preferredHandle: channelHandle || displayName,
      avatarUrl,
    };
  } catch {
    return null;
  }
}

Deno.serve(async (req: Request) => {
 try {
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

  const rawText = await readBoundedBodyText(req, MAX_BODY_BYTES);
  if (rawText === null) {
    return jsonResp({ error: "Payload too large" }, 413);
  }

  let parsedBody: unknown;
  try {
    parsedBody = JSON.parse(rawText);
  } catch {
    return jsonResp({ error: "Invalid JSON body" }, 400);
  }
  if (!parsedBody || typeof parsedBody !== "object" || Array.isArray(parsedBody)) {
    return jsonResp({ error: "JSON object body required" }, 400);
  }
  const body = parsedBody as Record<string, unknown>;

  const action = typeof body.action === "string" ? body.action.trim() : "";
  const hmacSecret = Deno.env.get("FERRIC_SYNC_HMAC_SECRET") || serviceKey;
  const hmacKey = await deriveHmacKey(hmacSecret);
  const admin = createClient(supabaseUrl, serviceKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  if (action === "auth") {
    const provider = typeof body.provider === "string" ? body.provider.trim() : "";
    if (provider !== "spotify" && provider !== "ytm" && provider !== "guest") {
      return jsonResp({ error: "Unsupported provider" }, 400);
    }
    const clientIp = extractClientIp(req);
    const ipLimit = provider === "guest" ? 40 : 120;
    const ipBucket = `auth-ip:${(await sha256Hex(`ferric-auth-ip-v1:${provider}:${clientIp}`)).slice(0, 24)}`;
    const { data: ipAllowed, error: ipRlErr } = await admin.rpc("ferric_check_sync_rate_limit", {
      p_owner_account: ipBucket,
      p_max_per_hour: ipLimit,
    });
    if (ipRlErr) {
      return jsonResp({ error: "Database rate-limit check failed" }, 503);
    }
    if (ipAllowed !== true) {
      return jsonResp({ error: "Rate limit exceeded" }, 429);
    }

    let verifiedIdentity: VerifiedIdentity | null = null;
    if (provider === "spotify") {
      const accessToken = typeof body.access_token === "string" ? body.access_token : "";
      verifiedIdentity = await verifySpotifyIdentity(accessToken);
    } else if (provider === "ytm") {
      const cookie = typeof body.cookie === "string" ? body.cookie : "";
      const sapisid = typeof body.sapisid === "string" ? body.sapisid : "";
      verifiedIdentity = await verifyYtmIdentity(cookie, sapisid);
    } else {
      const guestSecret = typeof body.guest_secret === "string" ? body.guest_secret : "";
      const guestOwner = await deriveGuestOwnerAccount(guestSecret);
      if (guestOwner) verifiedIdentity = { ownerAccount: guestOwner };
    }

    const ownerAccount = verifiedIdentity?.ownerAccount ?? null;
    if (!ownerAccount || !verifiedIdentity) {
      return jsonResp({ error: "Account verification failed" }, 401);
    }

    const { data: allowed, error: rlErr } = await admin.rpc("ferric_check_sync_rate_limit", {
      p_owner_account: `auth:${ownerAccount}`,
      p_max_per_hour: 240,
    });
    if (rlErr) {
      return jsonResp({ error: "Database rate-limit check failed" }, 503);
    }
    if (allowed !== true) {
      return jsonResp({ error: "Rate limit exceeded" }, 429);
    }

    let guestMigrated = 0;
    if (provider === "spotify" || provider === "ytm") {
      try {
        await syncVerifiedProfileIdentity(admin, verifiedIdentity);
      } catch {
        // Non-fatal: profile creation/backfill retries on next social call.
      }
      const rawGuestSecret = typeof body.guest_secret === "string" ? body.guest_secret : "";
      if (rawGuestSecret.trim().length >= 32) {
        try {
          const guestOwner = await deriveGuestOwnerAccount(rawGuestSecret);
          if (guestOwner) {
            guestMigrated = await retireGuestSocialAccount(admin, guestOwner, ownerAccount);
          }
        } catch {
          // Non-fatal: guest retirement retries on next auth/claim_guest.
        }
      }
    }

    const session = await mintSyncToken(ownerAccount, hmacKey);
    return jsonResp({
      owner_account: ownerAccount,
      token: session.token,
      expires_at: session.expires_at,
      guest_migrated: guestMigrated,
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
    p_max_per_hour: 1200,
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
    try {
      await retireGuestSocialAccount(admin, guestOwner, ownerAccount);
    } catch {
      // Non-fatal: play history already migrated.
    }
    return jsonResp({ migrated: Number(migrated ?? 0) });
  }

  if (action === "push") {
    const rawEvents = Array.isArray(body.events) ? body.events.slice(0, MAX_PUSH_BATCH) : null;
    if (!rawEvents) {
      return jsonResp({ error: "events array required" }, 400);
    }
    if (rawEvents.length === 0) {
      return jsonResp({ upserted: 0 });
    }
    const events = rawEvents.map((ev) => {
      if (!ev || typeof ev !== "object" || Array.isArray(ev)) return ev;
      const rec = ev as Record<string, unknown>;
      return {
        ...rec,
        thumbnail_url: sanitizeHttpsUrl(rec.thumbnail_url) || null,
      };
    });
    const { data: upserted, error } = await admin.rpc("ferric_upsert_play_history", {
      p_owner_account: ownerAccount,
      p_events: events,
    });
    if (error) {
      return jsonResp({ error: "Database write failed" }, 502);
    }
    if (ownerAccount.startsWith("spotify:") || ownerAccount.startsWith("ytm:")) {
      try {
        const { data: existingProf } = await admin
          .from("ferric_profiles")
          .select("owner_account")
          .eq("owner_account", ownerAccount)
          .maybeSingle();
        if (!existingProf) {
          let identityHint: Partial<VerifiedIdentity> | undefined;
          if (ownerAccount.startsWith("spotify:")) {
            const spId = ownerAccount.slice("spotify:".length);
            const meta = await fetchPublicSpotifyProfileMeta(spId);
            if (meta) {
              identityHint = {
                ownerAccount,
                displayName: meta.displayName,
                preferredHandle: meta.displayName,
                avatarUrl: meta.avatarUrl,
              };
            }
          }
          await ensureSocialProfile(admin, ownerAccount, identityHint);
        }
      } catch {
        // Non-fatal: play history push already succeeded.
      }
    }
    return jsonResp({ upserted: Number(upserted ?? 0) });
  }

  if (action === "pull") {
    const rawSince = Number(body.since_played_at ?? 0);
    const sincePlayedAt = Number.isFinite(rawSince) && rawSince > 0
      ? Math.min(Math.floor(rawSince), Number.MAX_SAFE_INTEGER)
      : 0;
    const sinceUid = typeof body.since_uid === "string" ? body.since_uid.trim().slice(0, 128) : "";
    const rawLimit = Number(body.limit ?? 300);
    const reqLimit = Number.isFinite(rawLimit) ? Math.floor(rawLimit) : 300;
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
      thumbnail_url: sanitizeHttpsUrl(r.thumbnail_url) || null,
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

  // =========================================================================
  // FERRIC SOCIAL ACTIONS (Profiles, Follows, Friend Activity, Playlists, Blend, Jam)
  // =========================================================================
  if (action === "social_me") {
    const row = await ensureSocialProfile(admin, ownerAccount);
    const profile = await hydrateProfileSummary(admin, row, ownerAccount, hmacKey);
    const { data: pls, error: plsErr } = await admin
      .from("ferric_shared_playlists")
      .select("playlist_id, owner_account, title, description, cover_url, track_count, saves_count, updated_at")
      .eq("owner_account", ownerAccount)
      .order("updated_at", { ascending: false })
      .limit(30);
    if (plsErr) return jsonResp({ error: "Could not load published playlists" }, 502);
    return jsonResp({
      profile,
      published_playlists: (pls ?? []).map((p: Record<string, unknown>) => ({
        playlist_id: String(p.playlist_id ?? ""),
        owner_account: String(p.owner_account ?? ""),
        owner_handle: profile.handle,
        owner_display_name: profile.display_name,
        title: String(p.title ?? ""),
        description: String(p.description ?? ""),
        cover_url: p.cover_url ? String(p.cover_url) : null,
        track_count: Number(p.track_count ?? 0),
        saves_count: Number(p.saves_count ?? 0),
      })),
    });
  }

  if (action === "social_update_profile") {
    const existing = await ensureSocialProfile(admin, ownerAccount);
    const nextHandle = body.handle !== undefined ? sanitizeHandle(body.handle) : String(existing.handle ?? "");
    if (nextHandle.length < 3 || nextHandle.length > 24) {
      return jsonResp({ error: "Handle must be 3-24 lowercase letters, digits, or underscores" }, 400);
    }
    const displayName = typeof body.display_name === "string"
      ? body.display_name.trim().slice(0, 64)
      : String(existing.display_name ?? "");
    const bio = typeof body.bio === "string" ? body.bio.trim().slice(0, 240) : String(existing.bio ?? "");
    let avatarUrl = String(existing.avatar_url ?? "");
    if (body.avatar_url !== undefined) {
      const rawAvatar = typeof body.avatar_url === "string" ? body.avatar_url.trim() : "";
      if (rawAvatar.length === 0) {
        avatarUrl = "";
      } else {
        const cleanAvatar = sanitizeHttpsUrl(rawAvatar);
        if (!cleanAvatar || !isTrustedAvatarUrl(cleanAvatar)) {
          return jsonResp({ error: "Avatar URL must use a supported Spotify or Google image host" }, 400);
        }
        avatarUrl = cleanAvatar;
      }
    }
    const verifiedSpotifyId = ownerAccount.startsWith("spotify:")
      ? sanitizeSpotifyUserId(ownerAccount.slice("spotify:".length))
      : "";
    let spotifyUid = String(existing.spotify_user_id ?? "");
    if (typeof body.spotify_user_id === "string") {
      const requestedSp = sanitizeSpotifyUserId(body.spotify_user_id);
      if (body.spotify_user_id.trim().length === 0) {
        spotifyUid = "";
      } else if (verifiedSpotifyId && requestedSp.toLowerCase() === verifiedSpotifyId.toLowerCase()) {
        spotifyUid = verifiedSpotifyId;
      } else if (
        spotifyUid &&
        requestedSp.toLowerCase() === sanitizeSpotifyUserId(spotifyUid).toLowerCase()
      ) {
        // Keep existing verified link unchanged
      } else {
        return jsonResp(
          { error: "Sign in with Spotify to link your verified Spotify user ID" },
          400,
        );
      }
    }
    const isPublic = typeof body.is_public === "boolean" ? body.is_public : existing.is_public !== false;
    const shareActivity = typeof body.share_activity === "boolean"
      ? body.share_activity
      : existing.share_activity !== false;
    const privUntil = typeof body.private_session === "boolean"
      ? (body.private_session ? new Date(Date.now() + 6 * 3600_000).toISOString() : null)
      : (existing.private_session_until ?? null);
    const inPrivate = Boolean(privUntil && new Date(String(privUntil)).getTime() > Date.now());

    // Update profile FIRST so a 409 handle conflict or DB error never mutates ferric_presence.
    const { data: updated, error } = await admin
      .from("ferric_profiles")
      .update({
        handle: nextHandle,
        display_name: displayName || nextHandle,
        bio,
        avatar_url: avatarUrl,
        spotify_user_id: spotifyUid,
        is_public: isPublic,
        share_activity: shareActivity,
        private_session_until: privUntil,
        updated_at: new Date().toISOString(),
      })
      .eq("owner_account", ownerAccount)
      .select("*")
      .single();
    if (error) {
      if (String(error.message ?? "").toLowerCase().includes("unique") || error.code === "23505") {
        return jsonResp({ error: "That @handle is already taken" }, 409);
      }
      return jsonResp({ error: "Profile update failed" }, 502);
    }

    if (!isPublic || inPrivate) {
      const { error: presErr } = await admin
        .from("ferric_presence")
        .update({
          track_id: "",
          title: "",
          artist: "",
          album: "",
          thumbnail_url: "",
          is_playing: false,
          position_ms: 0,
          updated_at: new Date(0).toISOString(),
        })
        .eq("owner_account", ownerAccount);
      if (presErr) return jsonResp({ error: "Presence privacy sync failed" }, 502);
    } else if (!shareActivity) {
      // Turning off Share Listening Activity hides only "Listening to" while keeping Online status intact.
      const { error: presErr } = await admin
        .from("ferric_presence")
        .upsert({
          owner_account: ownerAccount,
          track_id: "",
          title: "",
          artist: "",
          album: "",
          thumbnail_url: "",
          is_playing: false,
          position_ms: 0,
          updated_at: new Date().toISOString(),
        });
      if (presErr) return jsonResp({ error: "Presence privacy sync failed" }, 502);
    }

    const profile = await hydrateProfileSummary(admin, updated as Record<string, unknown>, ownerAccount, hmacKey);
    return jsonResp({ profile });
  }

  if (action === "social_search_profiles") {
    const rawSpIds = Array.isArray(body.spotify_user_ids) ? body.spotify_user_ids : [];
    const spIds = [...new Set(rawSpIds.map((x) => sanitizeSpotifyUserId(x)).filter((s) => s.length > 0))].slice(0, 100);
    if (spIds.length > 0) {
      const spLower = [...new Set(spIds.map((s) => s.toLowerCase()))];
      const spAll = [...new Set([...spIds, ...spLower])];
      const { data: rows, error } = await admin
        .from("ferric_profiles")
        .select("*")
        .eq("is_public", true)
        .in("spotify_user_id", spAll)
        .limit(100);
      if (error) return jsonResp({ error: "Profile match failed" }, 502);
      const hydrated = await hydrateProfilesBatch(admin, (rows ?? []) as Array<Record<string, unknown>>, ownerAccount, hmacKey);
      const profiles = hydrated
        .filter((p) => !p._is_blocked)
        .map((p) => stripInternalProfileFields(p));
      return jsonResp({ profiles });
    }
    const rawQ = typeof body.query === "string" ? body.query.trim().replace(/^@+/, "").slice(0, 64) : "";
    const escaped = rawQ.replace(/[^a-zA-Z0-9_ -]/g, "").trim();
    let mergedRows: Array<Record<string, unknown>> = [];
    if (escaped.length > 0) {
      const ilikeEscaped = escaped.replace(/_/g, "\\_");
      const { data: rows, error } = await admin
        .from("ferric_profiles")
        .select("*")
        .eq("is_public", true)
        .or(`handle.ilike.%${ilikeEscaped}%,display_name.ilike.%${ilikeEscaped}%`)
        .order("updated_at", { ascending: false })
        .limit(20);
      if (error) return jsonResp({ error: "Profile search failed" }, 502);
      mergedRows = (rows ?? []) as Array<Record<string, unknown>>;
    } else {
      // Discover feed: place recently-active online/listening users FIRST so active listeners
      // with older profiles are never truncated by the 30-row cap.
      const onlineCutoffIso = new Date(Date.now() - PRESENCE_ONLINE_TTL_MS).toISOString();
      const [{ data: activePres }, { data: recentProfs, error }] = await Promise.all([
        admin
          .from("ferric_presence")
          .select("owner_account")
          .gte("updated_at", onlineCutoffIso)
          .order("updated_at", { ascending: false })
          .limit(20),
        admin
          .from("ferric_profiles")
          .select("*")
          .eq("is_public", true)
          .order("updated_at", { ascending: false })
          .limit(20),
      ]);
      if (error) return jsonResp({ error: "Profile search failed" }, 502);
      const recentByOwner = new Map<string, Record<string, unknown>>();
      for (const r of (recentProfs ?? []) as Array<Record<string, unknown>>) {
        const key = String(r.owner_account ?? "");
        if (key) recentByOwner.set(key, r);
      }
      const activeIds = ((activePres ?? []) as Array<Record<string, unknown>>)
        .map((r) => String(r.owner_account ?? ""))
        .filter(Boolean);
      const missingActive = activeIds.filter((k) => !recentByOwner.has(k));
      const fetchedActiveByOwner = new Map<string, Record<string, unknown>>();
      if (missingActive.length > 0) {
        const { data: activeProfs } = await admin
          .from("ferric_profiles")
          .select("*")
          .eq("is_public", true)
          .in("owner_account", missingActive);
        for (const r of (activeProfs ?? []) as Array<Record<string, unknown>>) {
          const key = String(r.owner_account ?? "");
          if (key) fetchedActiveByOwner.set(key, r);
        }
      }
      const byOwner = new Map<string, Record<string, unknown>>();
      for (const key of activeIds) {
        const row = recentByOwner.get(key) ?? fetchedActiveByOwner.get(key);
        if (row) byOwner.set(key, row);
      }
      for (const [key, row] of recentByOwner.entries()) {
        if (!byOwner.has(key)) byOwner.set(key, row);
      }
      mergedRows = Array.from(byOwner.values()).slice(0, 30);
    }
    const hydrated = await hydrateProfilesBatch(admin, mergedRows, ownerAccount, hmacKey);
    const profiles = hydrated
      .filter((p) => !p._is_blocked)
      .map((p) => stripInternalProfileFields(p));
    if (escaped.length === 0) {
      profiles.sort((a, b) =>
        Number(b.now_playing_active) - Number(a.now_playing_active) ||
        Number(b.is_online) - Number(a.is_online) ||
        Number(b.presence_updated_at) - Number(a.presence_updated_at)
      );
    }
    return jsonResp({ profiles });
  }

  if (action === "social_get_profile") {
    const targetHandle = sanitizeHandle(body.handle);
    if (targetHandle.length < 3) {
      return jsonResp({ error: "Valid handle required" }, 400);
    }
    const { data: row, error: rowErr } = await admin
      .from("ferric_profiles")
      .select("*")
      .eq("handle", targetHandle)
      .maybeSingle();
    if (rowErr) return jsonResp({ error: "Profile lookup failed" }, 502);
    if (!row || (row.is_public === false && row.owner_account !== ownerAccount)) {
      return jsonResp({ error: "Profile not found" }, 404);
    }
    const realTargetAccount = String(row.owner_account ?? "");
    if (realTargetAccount !== ownerAccount && (await isBlockedBetween(admin, ownerAccount, realTargetAccount))) {
      return jsonResp({ error: "Profile not found" }, 404);
    }
    const profile = await hydrateProfileSummary(admin, row as Record<string, unknown>, ownerAccount, hmacKey);
    const rowPrivMs = row.private_session_until ? new Date(String(row.private_session_until)).getTime() : 0;
    const inPrivateSession = Number.isFinite(rowPrivMs) && rowPrivMs > Date.now();
    const canSeeActivity = Boolean(profile.is_self) ||
      (profile.share_activity !== false && !inPrivateSession);
    const [{ data: pls, error: plsErr }, { data: recentPlays, error: playsErr }] = await Promise.all([
      admin
        .from("ferric_shared_playlists")
        .select("playlist_id, owner_account, title, description, cover_url, track_count, saves_count, updated_at")
        .eq("owner_account", realTargetAccount)
        .order("updated_at", { ascending: false })
        .limit(30),
      canSeeActivity
        ? admin
            .from("ferric_play_history")
            .select("artist")
            .eq("owner_account", realTargetAccount)
            .order("played_at", { ascending: false })
            .limit(250)
        : Promise.resolve({ data: [], error: null }),
    ]);
    if (plsErr || playsErr) return jsonResp({ error: "Could not load profile details" }, 502);
    const artistCounts = new Map<string, number>();
    for (const r of (recentPlays ?? []) as Array<Record<string, unknown>>) {
      const a = String(r.artist ?? "").trim();
      if (a) artistCounts.set(a, (artistCounts.get(a) ?? 0) + 1);
    }
    const topArtists = [...artistCounts.entries()]
      .sort((a, b) => b[1] - a[1])
      .slice(0, 6)
      .map(([name]) => name);

    const publicOwner = String(profile.owner_account ?? "");
    return jsonResp({
      profile,
      top_artists: topArtists,
      published_playlists: (pls ?? []).map((p: Record<string, unknown>) => ({
        playlist_id: String(p.playlist_id ?? ""),
        owner_account: publicOwner,
        owner_handle: profile.handle,
        owner_display_name: profile.display_name,
        title: String(p.title ?? ""),
        description: String(p.description ?? ""),
        cover_url: p.cover_url ? String(p.cover_url) : null,
        track_count: Number(p.track_count ?? 0),
        saves_count: Number(p.saves_count ?? 0),
      })),
    });
  }

  if (action === "social_follow") {
    await ensureSocialProfile(admin, ownerAccount);
    const targetHandle = sanitizeHandle(body.handle);
    if (targetHandle.length < 3) {
      return jsonResp({ error: "Valid handle required" }, 400);
    }
    const { data: p, error: pErr } = await admin
      .from("ferric_profiles")
      .select("owner_account, is_public")
      .eq("handle", targetHandle)
      .maybeSingle();
    if (pErr) return jsonResp({ error: "Profile lookup failed" }, 502);
    const targetAccount = p?.owner_account ? String(p.owner_account) : "";
    const targetIsPublic = p?.is_public !== false;
    if (!targetAccount) {
      return jsonResp({ error: "Profile not found" }, 404);
    }
    if (targetAccount === ownerAccount) {
      return jsonResp({ error: "Cannot follow yourself" }, 400);
    }
    const blocked = await isBlockedBetween(admin, ownerAccount, targetAccount);
    const follow = body.follow !== false;
    if (follow) {
      if (!targetIsPublic || blocked) {
        return jsonResp({ error: "Profile not found" }, 404);
      }
      const { error } = await admin.from("ferric_follows").upsert({
        follower_account: ownerAccount,
        followee_account: targetAccount,
      });
      if (error) return jsonResp({ error: "Follow update failed" }, 502);
    } else {
      const { data: deletedRows, error } = await admin
        .from("ferric_follows")
        .delete()
        .eq("follower_account", ownerAccount)
        .eq("followee_account", targetAccount)
        .select("followee_account");
      if (error) return jsonResp({ error: "Unfollow update failed" }, 502);
      if ((!targetIsPublic || blocked) && (!Array.isArray(deletedRows) || deletedRows.length === 0)) {
        return jsonResp({ error: "Profile not found" }, 404);
      }
      if (!targetIsPublic || blocked) {
        return jsonResp({ following: false, followers_count: 0 });
      }
    }
    const { count: followers, error: countErr } = await admin
      .from("ferric_follows")
      .select("*", { count: "exact", head: true })
      .eq("followee_account", targetAccount);
    if (countErr) return jsonResp({ error: "Follow count failed" }, 502);
    return jsonResp({ following: follow, followers_count: Number(followers ?? 0) });
  }

  if (action === "social_remove_follower") {
    await ensureSocialProfile(admin, ownerAccount);
    const followerHandle = sanitizeHandle(body.follower_handle);
    if (followerHandle.length < 3) {
      return jsonResp({ error: "Valid follower_handle required" }, 400);
    }
    const { data: target, error: targetErr } = await admin
      .from("ferric_profiles")
      .select("owner_account")
      .eq("handle", followerHandle)
      .maybeSingle();
    if (targetErr) return jsonResp({ error: "Profile lookup failed" }, 502);
    if (!target?.owner_account) {
      return jsonResp({ error: "Follower not found" }, 404);
    }
    const followerAcc = String(target.owner_account);
    const { data: deletedRows, error } = await admin
      .from("ferric_follows")
      .delete()
      .eq("follower_account", followerAcc)
      .eq("followee_account", ownerAccount)
      .select("follower_account");
    if (error) return jsonResp({ error: "Could not remove follower" }, 502);
    if (!Array.isArray(deletedRows) || deletedRows.length === 0) {
      return jsonResp({ error: "Follower not found" }, 404);
    }
    return jsonResp({ ok: true });
  }

  if (action === "social_update_presence") {
    const prof = await ensureSocialProfile(admin, ownerAccount);
    const privUntilMs = prof.private_session_until ? new Date(String(prof.private_session_until)).getTime() : 0;
    if (prof.is_public === false || privUntilMs > Date.now()) {
      await admin
        .from("ferric_presence")
        .update({
          track_id: "",
          title: "",
          artist: "",
          album: "",
          thumbnail_url: "",
          is_playing: false,
          position_ms: 0,
          updated_at: new Date(0).toISOString(),
        })
        .eq("owner_account", ownerAccount);
      return jsonResp({ ok: true, shared: false });
    }
    const shareActivity = prof.share_activity !== false;
    const explicitOnline = body.online !== false;
    const trackId = typeof body.track_id === "string" ? body.track_id.trim().slice(0, 256) : "";
    const title = typeof body.title === "string" ? body.title.trim().slice(0, 256) : "";
    const artist = typeof body.artist === "string" ? body.artist.trim().slice(0, 256) : "";
    const album = typeof body.album === "string" ? body.album.trim().slice(0, 256) : "";
    const thumb = sanitizeHttpsUrl(body.thumbnail_url);
    const isPlaying = explicitOnline && shareActivity && Boolean(body.is_playing);
    const posMs = clampIntMs(body.position_ms);
    const hasFreshActivePlayback = async (excludeTrackId?: string): Promise<boolean> => {
      const { data: existingPres } = await admin
        .from("ferric_presence")
        .select("track_id, is_playing, title, updated_at")
        .eq("owner_account", ownerAccount)
        .maybeSingle();
      const existUpdatedMs = existingPres?.updated_at
        ? new Date(String(existingPres.updated_at)).getTime()
        : 0;
      const existFresh = Number.isFinite(existUpdatedMs) && (Date.now() - existUpdatedMs) <= 80_000;
      if (!existFresh || existingPres?.is_playing !== true || String(existingPres?.title ?? "").trim().length === 0) {
        return false;
      }
      if (excludeTrackId && String(existingPres?.track_id ?? "").trim() === excludeTrackId) {
        return false;
      }
      return true;
    };
    if (!explicitOnline) {
      // Multi-device guard: closing/backgrounding an idle device (explicit_pause !== true) must not
      // mark the account offline while another device on the same account is actively playing music.
      if (body.explicit_pause !== true && (await hasFreshActivePlayback())) {
        return jsonResp({ ok: true, shared: true, preserved_active: true });
      }
      const { error: presErr } = await admin.from("ferric_presence").upsert({
        owner_account: ownerAccount,
        track_id: shareActivity ? trackId : "",
        title: shareActivity ? title : "",
        artist: shareActivity ? artist : "",
        album: shareActivity ? album : "",
        thumbnail_url: shareActivity ? thumb : "",
        is_playing: false,
        position_ms: shareActivity ? posMs : 0,
        updated_at: new Date(0).toISOString(),
      });
      if (presErr) return jsonResp({ error: "Presence update failed" }, 502);
    } else if (!shareActivity) {
      const { error: presErr } = await admin.from("ferric_presence").upsert({
        owner_account: ownerAccount,
        track_id: "",
        title: "",
        artist: "",
        album: "",
        thumbnail_url: "",
        is_playing: false,
        position_ms: 0,
        updated_at: new Date().toISOString(),
      });
      if (presErr) return jsonResp({ error: "Presence update failed" }, 502);
      return jsonResp({ ok: true, shared: true, activity_shared: false });
    } else if (trackId && title) {
      // If a secondary device reports paused on track A while another device is actively playing
      // a different track B, keep track B's active playback intact.
      if (!isPlaying && body.explicit_pause !== true && (await hasFreshActivePlayback(trackId))) {
        return jsonResp({ ok: true, shared: true, preserved_active: true });
      }
      const { error: presErr } = await admin.from("ferric_presence").upsert({
        owner_account: ownerAccount,
        track_id: trackId,
        title,
        artist,
        album,
        thumbnail_url: thumb,
        is_playing: isPlaying,
        position_ms: posMs,
        updated_at: new Date().toISOString(),
      });
      if (presErr) return jsonResp({ error: "Presence update failed" }, 502);
    } else {
      // Multi-device guard: an idle periodic heartbeat from a paused/background device must NOT
      // erase an active "Listening to" track published by another device on the same account!
      if (body.explicit_pause !== true && (await hasFreshActivePlayback())) {
        return jsonResp({ ok: true, shared: true, preserved_active: true });
      }
      const { error: presErr } = await admin.from("ferric_presence").upsert({
        owner_account: ownerAccount,
        track_id: "",
        title: "",
        artist: "",
        album: "",
        thumbnail_url: "",
        is_playing: false,
        position_ms: 0,
        updated_at: new Date().toISOString(),
      });
      if (presErr) return jsonResp({ error: "Presence update failed" }, 502);
    }
    return jsonResp({ ok: true, shared: true });
  }

  if (action === "social_feed") {
    const { data: followRows, error: followErr } = await admin
      .from("ferric_follows")
      .select("followee_account")
      .eq("follower_account", ownerAccount)
      .limit(100);
    if (followErr) return jsonResp({ error: "Could not load friend feed" }, 502);
    const rawFollowIds = (followRows ?? [])
      .map((r: Record<string, unknown>) => String(r.followee_account ?? ""))
      .filter(Boolean);
    const blockedSet = await loadBlockedPeersForCandidates(admin, ownerAccount, rawFollowIds);
    const followIds = rawFollowIds.filter((id) => !blockedSet.has(id));
    if (followIds.length === 0) {
      return jsonResp({ items: [] });
    }
    const [{ data: profs, error: profsErr }, { data: presRows, error: presErr }] = await Promise.all([
      admin
        .from("ferric_profiles")
        .select("*")
        .in("owner_account", followIds)
        .eq("is_public", true)
        .eq("share_activity", true),
      admin.from("ferric_presence").select("*").in("owner_account", followIds).order("updated_at", { ascending: false }),
    ]);
    if (profsErr || presErr) return jsonResp({ error: "Could not load friend activity" }, 502);
    const profMap = new Map<string, Record<string, unknown>>();
    const nowMs = Date.now();
    for (const p of (profs ?? []) as Array<Record<string, unknown>>) {
      const privMs = p.private_session_until ? new Date(String(p.private_session_until)).getTime() : 0;
      if (privMs <= nowMs) {
        profMap.set(String(p.owner_account ?? ""), p);
      }
    }
    const visiblePres = ((presRows ?? []) as Array<Record<string, unknown>>)
      .filter((pr) => {
        const updMs = pr.updated_at ? new Date(String(pr.updated_at)).getTime() : 0;
        return updMs > 0 && profMap.has(String(pr.owner_account ?? "")) && String(pr.title ?? "").trim().length > 0;
      });
    const items = await Promise.all(
      visiblePres.map(async (pr) => {
        const rawAcc = String(pr.owner_account ?? "");
        const p = profMap.get(rawAcc)!;
        const updMs = pr.updated_at ? new Date(String(pr.updated_at)).getTime() : 0;
        const freshPlaying = updMs > 0 && (nowMs - updMs) <= PRESENCE_ONLINE_TTL_MS && Boolean(pr.is_playing);
        return {
          owner_account: await opaquePublicAccountId(rawAcc, hmacKey),
          handle: String(p.handle ?? ""),
          display_name: String(p.display_name ?? ""),
          avatar_url: p.avatar_url ? String(p.avatar_url) : null,
          track_id: String(pr.track_id ?? ""),
          title: String(pr.title ?? ""),
          artist: String(pr.artist ?? ""),
          album: String(pr.album ?? ""),
          thumbnail_url: pr.thumbnail_url ? String(pr.thumbnail_url) : null,
          is_playing: freshPlaying,
          updated_at: updMs > 0 ? Math.floor(updMs / 1000) : 0,
          source: "ferric",
        };
      }),
    );
    return jsonResp({ items });
  }

  if (action === "social_publish_playlist") {
    const prof = await ensureSocialProfile(admin, ownerAccount);
    const rawPid = typeof body.playlist_id === "string" ? body.playlist_id.trim().slice(0, 64) : "";
    const title = typeof body.title === "string" ? body.title.trim().slice(0, 120) : "";
    const description = typeof body.description === "string" ? body.description.trim().slice(0, 320) : "";
    const coverUrl = sanitizeHttpsUrl(body.cover_url);
    const tracks = sanitizePlaylistTracks(body.tracks);
    if (!title || tracks.length === 0) {
      return jsonResp({ error: "Playlist title and at least 1 track required" }, 400);
    }
    const digest = new Uint8Array(
      await crypto.subtle.digest("SHA-256", encoder.encode(`${ownerAccount}:${rawPid || title}`)),
    );
    let pidHex = "";
    for (let i = 0; i < 8; i++) pidHex += digest[i].toString(16).padStart(2, "0");
    const playlistId = `fpl_${pidHex}`;
    const { data: existingPl, error: existingPlErr } = await admin
      .from("ferric_shared_playlists")
      .select("owner_account")
      .eq("playlist_id", playlistId)
      .maybeSingle();
    if (existingPlErr) return jsonResp({ error: "Publish playlist failed" }, 502);
    if (existingPl && String(existingPl.owner_account ?? "") !== ownerAccount) {
      return jsonResp({ error: "Playlist ID conflict" }, 409);
    }
    if (!existingPl) {
      const { count: plCount, error: plCountErr } = await admin
        .from("ferric_shared_playlists")
        .select("playlist_id", { count: "exact", head: true })
        .eq("owner_account", ownerAccount);
      if (plCountErr) return jsonResp({ error: "Publish playlist failed" }, 502);
      if ((plCount ?? 0) >= 50) {
        return jsonResp({ error: "Published playlist limit (50) reached. Unpublish one first." }, 400);
      }
    }
    const resolvedCover = coverUrl || (typeof tracks[0]?.thumbnail_url === "string" ? String(tracks[0].thumbnail_url) : "");

    const { data: saved, error } = await admin
      .from("ferric_shared_playlists")
      .upsert({
        playlist_id: playlistId,
        owner_account: ownerAccount,
        title,
        description,
        cover_url: resolvedCover,
        tracks_json: tracks,
        track_count: tracks.length,
        updated_at: new Date().toISOString(),
      })
      .select("playlist_id, owner_account, title, description, cover_url, track_count, saves_count")
      .single();
    if (error) return jsonResp({ error: "Publish playlist failed" }, 502);
    return jsonResp({
      playlist: {
        playlist_id: String(saved.playlist_id),
        owner_account: ownerAccount,
        owner_handle: String(prof.handle ?? ""),
        owner_display_name: String(prof.display_name ?? ""),
        title: String(saved.title),
        description: String(saved.description ?? ""),
        cover_url: saved.cover_url ? String(saved.cover_url) : null,
        track_count: Number(saved.track_count ?? tracks.length),
        saves_count: Number(saved.saves_count ?? 0),
      },
    });
  }

  if (action === "social_unpublish_playlist") {
    await ensureSocialProfile(admin, ownerAccount);
    const playlistId = typeof body.playlist_id === "string" ? body.playlist_id.trim().slice(0, 96) : "";
    if (!playlistId) return jsonResp({ error: "playlist_id required" }, 400);
    const { error } = await admin
      .from("ferric_shared_playlists")
      .delete()
      .eq("playlist_id", playlistId)
      .eq("owner_account", ownerAccount);
    if (error) return jsonResp({ error: "Could not unpublish playlist" }, 502);
    return jsonResp({ ok: true });
  }

  if (action === "social_get_playlist") {
    await ensureSocialProfile(admin, ownerAccount);
    const playlistId = typeof body.playlist_id === "string" ? body.playlist_id.trim().slice(0, 96) : "";
    if (!playlistId) return jsonResp({ error: "playlist_id required" }, 400);
    const { data: pl, error: plErr } = await admin
      .from("ferric_shared_playlists")
      .select("*")
      .eq("playlist_id", playlistId)
      .maybeSingle();
    if (plErr) return jsonResp({ error: "Could not load playlist" }, 502);
    if (!pl) return jsonResp({ error: "Playlist not found" }, 404);
    const { data: ownerProf, error: ownerProfErr } = await admin
      .from("ferric_profiles")
      .select("handle, display_name, is_public")
      .eq("owner_account", pl.owner_account)
      .maybeSingle();
    if (ownerProfErr) return jsonResp({ error: "Could not load playlist owner" }, 502);
    if (
      pl.owner_account !== ownerAccount &&
      (ownerProf?.is_public === false ||
        (await isBlockedBetween(admin, ownerAccount, String(pl.owner_account ?? ""))))
    ) {
      return jsonResp({ error: "Playlist not found" }, 404);
    }
    let savesCount = Number(pl.saves_count ?? 0);
    if (body.increment_save === true && pl.owner_account !== ownerAccount) {
      const { data: nextSaves, error: saveRpcErr } = await admin.rpc("ferric_record_playlist_save", {
        p_playlist_id: playlistId,
        p_saver_account: ownerAccount,
      });
      if (!saveRpcErr) {
        if (typeof nextSaves === "number" && nextSaves === -1) {
          return jsonResp({ error: "Playlist not found" }, 404);
        }
        if (typeof nextSaves !== "number" || nextSaves < 0) {
          return jsonResp({ error: "Could not record playlist save" }, 502);
        }
        savesCount = nextSaves;
      } else if (isMissingRpcError(saveRpcErr)) {
        // Backwards-compatible fallback only when migration 05 has not been applied yet
        const { error: fbErr } = await admin
          .from("ferric_shared_playlists")
          .update({ saves_count: savesCount + 1 })
          .eq("playlist_id", playlistId);
        if (fbErr) return jsonResp({ error: "Could not record playlist save" }, 502);
        savesCount += 1;
      } else {
        return jsonResp({ error: "Could not record playlist save" }, 502);
      }
    }
    const publicPlOwner = pl.owner_account === ownerAccount
      ? ownerAccount
      : await opaquePublicAccountId(String(pl.owner_account), hmacKey);
    return jsonResp({
      playlist: {
        playlist_id: String(pl.playlist_id),
        owner_account: publicPlOwner,
        owner_handle: String(ownerProf?.handle ?? ""),
        owner_display_name: String(ownerProf?.display_name ?? ""),
        title: String(pl.title ?? ""),
        description: String(pl.description ?? ""),
        cover_url: pl.cover_url ? String(pl.cover_url) : null,
        track_count: Number(pl.track_count ?? 0),
        saves_count: savesCount,
      },
      tracks: Array.isArray(pl.tracks_json) ? pl.tracks_json : [],
    });
  }

  if (action === "social_blend") {
    const myProf = await ensureSocialProfile(admin, ownerAccount);
    const targetHandle = sanitizeHandle(body.handle);
    if (targetHandle.length < 3) {
      return jsonResp({ error: "Valid friend handle required for Blend" }, 400);
    }
    const { data: targetData, error: targetErr } = await admin
      .from("ferric_profiles")
      .select("*")
      .eq("handle", targetHandle)
      .maybeSingle();
    if (targetErr) return jsonResp({ error: "Could not load Blend profile" }, 502);
    const targetProf = targetData as Record<string, unknown> | null;
    const targetAccount = targetProf?.owner_account ? String(targetProf.owner_account) : "";
    if (!targetProf || !targetAccount || targetAccount === ownerAccount) {
      return jsonResp({ error: "Friend profile not found for Blend" }, 404);
    }
    if (await isBlockedBetween(admin, ownerAccount, targetAccount)) {
      return jsonResp({ error: "Friend profile not found for Blend" }, 404);
    }
    const targetPrivUntilMs = targetProf.private_session_until
      ? new Date(String(targetProf.private_session_until)).getTime()
      : 0;
    if (targetProf.is_public === false) {
      return jsonResp({ error: "Friend profile not found for Blend" }, 404);
    }
    if (targetProf.share_activity === false || targetPrivUntilMs > Date.now()) {
      return jsonResp({ error: "This user's listening activity is private" }, 403);
    }
    const [{ data: myRows, error: myErr }, { data: friendRows, error: friendErr }] = await Promise.all([
      admin
        .from("ferric_play_history")
        .select("track_id, title, artist, album, duration_ms, thumbnail_url")
        .eq("owner_account", ownerAccount)
        .order("played_at", { ascending: false })
        .limit(300),
      admin
        .from("ferric_play_history")
        .select("track_id, title, artist, album, duration_ms, thumbnail_url")
        .eq("owner_account", targetAccount)
        .order("played_at", { ascending: false })
        .limit(300),
    ]);
    if (myErr || friendErr) return jsonResp({ error: "Could not compute Blend history" }, 502);
    type RowRec = Record<string, unknown>;
    const aggregate = (rows: RowRec[]) => {
      const artists = new Map<string, number>();
      const tracks = new Map<string, { rec: RowRec; plays: number }>();
      for (const r of rows) {
        const a = String(r.artist ?? "").trim();
        const tid = String(r.track_id ?? "").trim();
        const title = String(r.title ?? "").trim();
        if (a) artists.set(a.toLowerCase(), (artists.get(a.toLowerCase()) ?? 0) + 1);
        if (tid && title) {
          const prev = tracks.get(tid);
          if (prev) prev.plays += 1;
          else tracks.set(tid, { rec: r, plays: 1 });
        }
      }
      return { artists, tracks };
    };
    const mine = aggregate((myRows ?? []) as RowRec[]);
    const theirs = aggregate((friendRows ?? []) as RowRec[]);
    const sharedArtistKeys = [...mine.artists.keys()].filter((k) => theirs.artists.has(k));
    const unionCount = new Set([...mine.artists.keys(), ...theirs.artists.keys()]).size;
    const rawOverlap = unionCount > 0 ? sharedArtistKeys.length / unionCount : 0;
    const sharedTracks = [...mine.tracks.keys()].filter((k) => theirs.tracks.has(k));
    const tasteScore = Math.max(
      18,
      Math.min(99, Math.round(28 + rawOverlap * 56 + Math.min(sharedTracks.length, 8) * 3)),
    );

    const myTop = [...mine.tracks.values()].sort((a, b) => b.plays - a.plays);
    const friendTop = [...theirs.tracks.values()].sort((a, b) => b.plays - a.plays);
    const seen = new Set<string>();
    const blended: Array<Record<string, unknown>> = [];
    const myTag = `@${String(myProf.handle ?? "you")}`;
    const friendTag = `@${String(targetProf.handle ?? "friend")}`;
    const pushRow = (r: RowRec, pickedBy: string) => {
      const tid = String(r.track_id ?? "");
      if (!tid || seen.has(tid) || blended.length >= 24) return;
      seen.add(tid);
      blended.push({
        track_id: tid,
        title: String(r.title ?? ""),
        artist: String(r.artist ?? ""),
        album: String(r.album ?? ""),
        duration_ms: Number(r.duration_ms ?? 0),
        thumbnail_url: sanitizeHttpsUrl(r.thumbnail_url) || null,
        picked_by: pickedBy,
      });
    };
    let bondedTrack: string | null = null;
    for (const tid of sharedTracks.slice(0, 6)) {
      const m = mine.tracks.get(tid);
      if (m) {
        if (!bondedTrack) bondedTrack = `${String(m.rec.title ?? "")} — ${String(m.rec.artist ?? "")}`;
        pushRow(m.rec, "Both");
      }
    }
    for (let i = 0; i < 12; i++) {
      if (myTop[i]) pushRow(myTop[i].rec, myTag);
      if (friendTop[i]) pushRow(friendTop[i].rec, friendTag);
    }
    const displayShared: string[] = [];
    for (const r of [...((myRows ?? []) as RowRec[]), ...((friendRows ?? []) as RowRec[])]) {
      const a = String(r.artist ?? "").trim();
      if (a && sharedArtistKeys.includes(a.toLowerCase()) && !displayShared.includes(a)) {
        displayShared.push(a);
        if (displayShared.length >= 5) break;
      }
    }
    const matchLevel = tasteScore >= 88
      ? "Sonic Soulmates"
      : tasteScore >= 72
      ? "In Perfect Sync"
      : tasteScore >= 52
      ? "Same Wavelength"
      : tasteScore >= 34
      ? "Opposites Attract"
      : "Wild Contrast";
    return jsonResp({
      my_display_name: String(myProf.display_name ?? myProf.handle ?? "You"),
      friend_handle: String(targetProf.handle ?? ""),
      friend_display_name: String(targetProf.display_name ?? targetProf.handle ?? "Friend"),
      taste_match_pct: tasteScore,
      match_level: matchLevel,
      bonded_track: bondedTrack,
      shared_artists: displayShared,
      tracks: blended,
    });
  }

  if (action === "social_list_follows") {
    const rawKind = typeof body.kind === "string" ? body.kind.trim().toLowerCase() : "following";
    const kind = rawKind === "followers" ? "followers" : rawKind === "friends" ? "friends" : "following";
    const targetHandle = sanitizeHandle(body.handle);
    let targetAccount = ownerAccount;
    if (targetHandle.length >= 3) {
      const { data: p, error: pErr } = await admin
        .from("ferric_profiles")
        .select("owner_account, is_public")
        .eq("handle", targetHandle)
        .maybeSingle();
      if (pErr) return jsonResp({ error: "Could not look up profile" }, 502);
      if (!p?.owner_account) return jsonResp({ error: "Profile not found" }, 404);
      targetAccount = String(p.owner_account);
      if (targetAccount !== ownerAccount && (p.is_public === false || (await isBlockedBetween(admin, ownerAccount, targetAccount)))) {
        return jsonResp({ error: "Profile not found" }, 404);
      }
    }
    let ids: string[] = [];
    if (kind === "friends") {
      const [{ data: outEdges, error: outErr }, { data: inEdges, error: inErr }] = await Promise.all([
        admin.from("ferric_follows").select("followee_account").eq("follower_account", targetAccount).limit(500),
        admin.from("ferric_follows").select("follower_account").eq("followee_account", targetAccount).limit(500),
      ]);
      if (outErr || inErr) return jsonResp({ error: "Could not load friends list" }, 502);
      const inSet = new Set(
        (inEdges ?? []).map((e: Record<string, unknown>) => String(e.follower_account ?? "")).filter(Boolean),
      );
      ids = (outEdges ?? [])
        .map((e: Record<string, unknown>) => String(e.followee_account ?? ""))
        .filter((id) => id && inSet.has(id))
        .slice(0, 120);
    } else {
      const { data: edges, error: edgesErr } = kind === "followers"
        ? await admin.from("ferric_follows").select("follower_account").eq("followee_account", targetAccount).limit(120)
        : await admin.from("ferric_follows").select("followee_account").eq("follower_account", targetAccount).limit(120);
      if (edgesErr) return jsonResp({ error: "Could not load follows list" }, 502);
      ids = (edges ?? []).map((e: Record<string, unknown>) =>
        String(kind === "followers" ? e.follower_account ?? "" : e.followee_account ?? ""),
      ).filter(Boolean);
    }
    if (ids.length === 0) return jsonResp({ profiles: [] });
    const { data: rows, error: rowsErr } = await admin.from("ferric_profiles").select("*").in("owner_account", ids);
    if (rowsErr) return jsonResp({ error: "Could not load follow profiles" }, 502);
    const hydrated = await hydrateProfilesBatch(admin, (rows ?? []) as Array<Record<string, unknown>>, ownerAccount, hmacKey);
    const profiles = hydrated
      .filter((p) => !p._is_blocked && (p.is_self || p.is_public))
      .map((p) => stripInternalProfileFields(p));
    profiles.sort((a, b) =>
      Number(b.now_playing_active) - Number(a.now_playing_active) ||
      Number(b.is_online) - Number(a.is_online) ||
      Number(b.presence_updated_at) - Number(a.presence_updated_at)
    );
    return jsonResp({ profiles });
  }

  if (action === "social_inbox") {
    await ensureSocialProfile(admin, ownerAccount);
    const pgQuote = (v: string) => `"${v.replace(/["\\]/g, "")}"`;
    const qMe = pgQuote(ownerAccount);
    const [
      { data: msgs, error: msgsErr },
      { data: threadRows, error: threadErr },
      { data: myGroups, error: myGroupsErr },
    ] = await Promise.all([
      admin
        .from("ferric_messages")
        .select("*")
        .or(`sender_account.eq.${qMe},recipient_account.eq.${qMe}`)
        .order("created_at", { ascending: false })
        .limit(250),
      admin
        .from("ferric_dm_threads")
        .select("*")
        .eq("owner_account", ownerAccount)
        .order("updated_at", { ascending: false })
        .limit(250),
      admin.from("ferric_chat_group_members").select("group_id, last_read_at").eq("member_account", ownerAccount).limit(30),
    ]);
    if (msgsErr || threadErr || myGroupsErr) {
      return jsonResp({ error: "Could not load inbox" }, 502);
    }

    const threadMap = new Map<string, Record<string, unknown>>();
    for (const tr of (threadRows ?? []) as Array<Record<string, unknown>>) {
      threadMap.set(String(tr.peer_account ?? ""), tr);
    }
    const peerLastMsg = new Map<string, Record<string, unknown>>();
    const peerUnread = new Map<string, number>();
    for (const m of (msgs ?? []) as Array<Record<string, unknown>>) {
      const sender = String(m.sender_account ?? "");
      const recipient = String(m.recipient_account ?? "");
      const peer = sender === ownerAccount ? recipient : sender;
      if (!peer) continue;
      if (!peerLastMsg.has(peer)) {
        peerLastMsg.set(peer, m);
      }
      if (recipient === ownerAccount) {
        const tr = threadMap.get(peer);
        const lastReadMs = tr?.last_read_at ? new Date(String(tr.last_read_at)).getTime() : 0;
        const createdMs = m.created_at ? new Date(String(m.created_at)).getTime() : 0;
        if (createdMs > lastReadMs) {
          peerUnread.set(peer, (peerUnread.get(peer) ?? 0) + 1);
        }
      }
    }

    // Candidate-scoped block check (zero truncation regardless of total blocklist size)
    const allDmPeers = [...peerLastMsg.keys()];
    const { data: blockedByPeerRows, error: blockedByPeerErr } = allDmPeers.length > 0
      ? await admin
          .from("ferric_dm_threads")
          .select("owner_account")
          .eq("peer_account", ownerAccount)
          .eq("status", "blocked")
          .in("owner_account", allDmPeers)
      : { data: [], error: null };
    if (blockedByPeerErr) {
      return jsonResp({ error: "Could not load inbox" }, 502);
    }
    const blockedByPeerSet = new Set<string>(
      ((blockedByPeerRows ?? []) as Array<Record<string, unknown>>)
        .map((r) => String(r.owner_account ?? ""))
        .filter(Boolean),
    );

    const peerIds = allDmPeers.filter((peer) => {
      const st = String(threadMap.get(peer)?.status ?? "accepted");
      if (st === "declined") return false;
      if (blockedByPeerSet.has(peer) && st !== "blocked") return false;
      return true;
    });
    const { data: peerProfs, error: peerProfsErr } = peerIds.length > 0
      ? await admin.from("ferric_profiles").select("*").in("owner_account", peerIds)
      : { data: [], error: null };
    if (peerProfsErr) return jsonResp({ error: "Could not load inbox profiles" }, 502);
    const hydratedList = await hydrateProfilesBatch(
      admin,
      (peerProfs ?? []) as Array<Record<string, unknown>>,
      ownerAccount,
      hmacKey,
    );
    const hydratedPeers = new Map<string, (typeof hydratedList)[number]>();
    for (const h of hydratedList) {
      hydratedPeers.set(h._raw_owner_account, h);
    }

    const dmThreads = peerIds
      .map((peer) => {
        const p = hydratedPeers.get(peer);
        const m = peerLastMsg.get(peer);
        if (!p || !m) return null;
        const tr = threadMap.get(peer);
        const status = tr?.status
          ? String(tr.status)
          : (p.is_following || String(m.sender_account ?? "") === ownerAccount ? "accepted" : "pending");
        const blockedByMe = tr?.status === "blocked";
        if (blockedByPeerSet.has(peer) && !blockedByMe) return null;
        const effectiveStatus = blockedByMe ? "blocked" : status;
        const unread = effectiveStatus === "blocked" ? 0 : (peerUnread.get(peer) ?? 0);
        return {
          peer_handle: p.handle,
          peer_display_name: p.display_name,
          peer_avatar_url: p.avatar_url,
          is_friend: p.is_friend,
          is_following: p.is_following,
          follows_you: p.follows_you,
          now_playing_title: p.now_playing_title,
          now_playing_active: p.now_playing_active,
          status: effectiveStatus,
          unread_count: unread,
          last_message_preview: formatMessagePreview(m),
          last_message_at: m.created_at ? Math.floor(new Date(String(m.created_at)).getTime() / 1000) : 0,
          last_sender_is_mine: String(m.sender_account ?? "") === ownerAccount,
        };
      })
      .filter((x): x is NonNullable<typeof x> => x !== null)
      .sort((a, b) => b.last_message_at - a.last_message_at);

    // Hydrate Group Chats
    const groupReadMap = new Map<string, number>();
    const groupIds = ((myGroups ?? []) as Array<Record<string, unknown>>)
      .map((g) => {
        const gid = String(g.group_id ?? "");
        const ms = g.last_read_at ? new Date(String(g.last_read_at)).getTime() : 0;
        if (gid) groupReadMap.set(gid, ms);
        return gid;
      })
      .filter(Boolean);

    const groups: Array<Record<string, unknown>> = [];
    if (groupIds.length > 0) {
      const [
        { data: grpRows, error: grpRowsErr },
        { data: grpMembers, error: grpMembersErr },
        { data: grpMsgs, error: grpMsgsErr },
      ] = await Promise.all([
        admin.from("ferric_chat_groups").select("*").in("group_id", groupIds),
        admin.from("ferric_chat_group_members").select("group_id, member_account").in("group_id", groupIds),
        admin.from("ferric_group_messages").select("*").in("group_id", groupIds).order("created_at", { ascending: false }).limit(200),
      ]);
      if (grpRowsErr || grpMembersErr || grpMsgsErr) {
        return jsonResp({ error: "Could not load group inbox" }, 502);
      }
      const memIds = new Set<string>();
      const grpMemAccounts = new Map<string, string[]>();
      for (const gm of (grpMembers ?? []) as Array<Record<string, unknown>>) {
        const gid = String(gm.group_id ?? "");
        const ma = String(gm.member_account ?? "");
        if (!gid || !ma) continue;
        memIds.add(ma);
        const list = grpMemAccounts.get(gid) ?? [];
        list.push(ma);
        grpMemAccounts.set(gid, list);
      }
      const { data: memProfs, error: memProfsErr } = memIds.size > 0
        ? await admin.from("ferric_profiles").select("owner_account, handle").in("owner_account", [...memIds])
        : { data: [], error: null };
      if (memProfsErr) return jsonResp({ error: "Could not load group members" }, 502);
      const handleByAcc = new Map<string, string>();
      for (const mp of (memProfs ?? []) as Array<Record<string, unknown>>) {
        handleByAcc.set(String(mp.owner_account ?? ""), String(mp.handle ?? ""));
      }
      const grpMsgSenders = [...new Set(
        ((grpMsgs ?? []) as Array<Record<string, unknown>>)
          .map((gm) => String(gm.sender_account ?? ""))
          .filter((s) => s && s !== ownerAccount),
      )];
      const blockedGrpSenders = await loadBlockedPeersForCandidates(admin, ownerAccount, grpMsgSenders);
      const latestGrpMsg = new Map<string, Record<string, unknown>>();
      const grpUnread = new Map<string, number>();
      for (const gm of (grpMsgs ?? []) as Array<Record<string, unknown>>) {
        const gid = String(gm.group_id ?? "");
        const senderAcc = String(gm.sender_account ?? "");
        if (!gid || blockedGrpSenders.has(senderAcc)) continue;
        if (!latestGrpMsg.has(gid)) latestGrpMsg.set(gid, gm);
        const createdMs = gm.created_at ? new Date(String(gm.created_at)).getTime() : 0;
        const lastReadMs = groupReadMap.get(gid) ?? 0;
        if (senderAcc !== ownerAccount && createdMs > lastReadMs) {
          grpUnread.set(gid, (grpUnread.get(gid) ?? 0) + 1);
        }
      }
      for (const g of (grpRows ?? []) as Array<Record<string, unknown>>) {
        const gid = String(g.group_id ?? "");
        const mems = (grpMemAccounts.get(gid) ?? []).map((a) => handleByAcc.get(a) ?? "").filter(Boolean);
        const lm = latestGrpMsg.get(gid);
        const ts = lm?.created_at
          ? Math.floor(new Date(String(lm.created_at)).getTime() / 1000)
          : (g.updated_at ? Math.floor(new Date(String(g.updated_at)).getTime() / 1000) : 0);
        groups.push({
          group_id: gid,
          name: String(g.name ?? "Group Chat"),
          member_handles: mems,
          member_count: mems.length,
          unread_count: grpUnread.get(gid) ?? 0,
          last_message_preview: lm ? formatMessagePreview(lm) : "Group created",
          last_message_at: ts,
        });
      }
      groups.sort((a, b) => Number(b.last_message_at) - Number(a.last_message_at));
    }

    const pendingRequestsCount = dmThreads.filter((t) => t.status === "pending").length;
    const totalUnread =
      dmThreads.filter((t) => t.status === "accepted").reduce((acc, t) => acc + t.unread_count, 0) +
      groups.reduce((acc, g) => acc + Number(g.unread_count ?? 0), 0) +
      pendingRequestsCount;

    return jsonResp({
      dm_threads: dmThreads,
      groups,
      total_unread: totalUnread,
      pending_requests_count: pendingRequestsCount,
    });
  }

  if (action === "social_thread_messages") {
    const myProf = await ensureSocialProfile(admin, ownerAccount);
    const myHandle = String(myProf.handle ?? "");
    const groupId = typeof body.group_id === "string" ? body.group_id.trim().slice(0, 64) : "";
    const markRead = body.mark_read !== false;

    if (groupId) {
      const { data: mem, error: memErr } = await admin
        .from("ferric_chat_group_members")
        .select("group_id")
        .eq("group_id", groupId)
        .eq("member_account", ownerAccount)
        .maybeSingle();
      if (memErr) return jsonResp({ error: "Could not verify group membership" }, 502);
      if (!mem) return jsonResp({ error: "Not a member of this group" }, 403);
      if (markRead) {
        await admin
          .from("ferric_chat_group_members")
          .update({ last_read_at: new Date().toISOString() })
          .eq("group_id", groupId)
          .eq("member_account", ownerAccount);
      }
      const [
        { data: grp, error: grpErr },
        { data: mems, error: memsErr },
        { data: msgs, error: msgsErr },
      ] = await Promise.all([
        admin.from("ferric_chat_groups").select("name").eq("group_id", groupId).single(),
        admin.from("ferric_chat_group_members").select("member_account").eq("group_id", groupId),
        admin.from("ferric_group_messages").select("*").eq("group_id", groupId).order("created_at", { ascending: false }).limit(80),
      ]);
      if (grpErr || memsErr || msgsErr) return jsonResp({ error: "Could not load group messages" }, 502);
      const msgSenders = [...new Set(
        ((msgs ?? []) as Array<Record<string, unknown>>)
          .map((m) => String(m.sender_account ?? ""))
          .filter((s) => s && s !== ownerAccount),
      )];
      const blockedGrpSenders = await loadBlockedPeersForCandidates(admin, ownerAccount, msgSenders);
      const visibleGrpMsgs = ((msgs ?? []) as Array<Record<string, unknown>>)
        .filter((m) => !blockedGrpSenders.has(String(m.sender_account ?? "")));
      const accIds = new Set<string>();
      for (const m of (mems ?? []) as Array<Record<string, unknown>>) accIds.add(String(m.member_account ?? ""));
      for (const m of visibleGrpMsgs) accIds.add(String(m.sender_account ?? ""));
      const { data: profs, error: profsErr } = accIds.size > 0
        ? await admin.from("ferric_profiles").select("owner_account, handle, display_name").in("owner_account", [...accIds])
        : { data: [], error: null };
      if (profsErr) return jsonResp({ error: "Could not load group member profiles" }, 502);
      const pmap = new Map<string, Record<string, unknown>>();
      for (const p of (profs ?? []) as Array<Record<string, unknown>>) pmap.set(String(p.owner_account ?? ""), p);
      const memHandles = ((mems ?? []) as Array<Record<string, unknown>>)
        .map((m) => `@${String(pmap.get(String(m.member_account ?? ""))?.handle ?? "")}`)
        .filter((s) => s.length > 1);
      const items = visibleGrpMsgs.reverse().map((m) => {
        const sp = pmap.get(String(m.sender_account ?? ""));
        return {
          id: Number(m.id ?? 0),
          is_group: true,
          group_id: groupId,
          sender_handle: String(sp?.handle ?? ""),
          sender_display_name: String(sp?.display_name ?? ""),
          recipient_handle: "",
          recipient_display_name: "",
          is_mine: String(m.sender_account ?? "") === ownerAccount,
          body: String(m.body ?? ""),
          track_id: m.track_id ? String(m.track_id) : null,
          track_title: m.track_title ? String(m.track_title) : null,
          track_artist: m.track_artist ? String(m.track_artist) : null,
          track_thumbnail_url: m.track_thumbnail_url ? String(m.track_thumbnail_url) : null,
          jam_room_code: m.jam_room_code ? String(m.jam_room_code) : null,
          playlist_id: m.playlist_id ? String(m.playlist_id) : null,
          playlist_title: m.playlist_title ? String(m.playlist_title) : null,
          playlist_cover_url: m.playlist_cover_url ? String(m.playlist_cover_url) : null,
          blend_friend_handle: m.blend_friend_handle ? String(m.blend_friend_handle) : null,
          blend_score: Number(m.blend_score ?? 0),
          reactions: formatReactions(m.reactions_json, ownerAccount, myHandle),
          created_at: m.created_at ? Math.floor(new Date(String(m.created_at)).getTime() / 1000) : 0,
        };
      });
      return jsonResp({
        status: "accepted",
        is_group: true,
        title: String(grp?.name ?? "Group Chat"),
        subtitle: memHandles.join(", "),
        is_friend: true,
        messages: items,
      });
    }

    const peerHandle = sanitizeHandle(body.peer_handle);
    if (peerHandle.length < 3) return jsonResp({ error: "peer_handle or group_id required" }, 400);
    const { data: peerRow, error: peerErr } = await admin.from("ferric_profiles").select("*").eq("handle", peerHandle).maybeSingle();
    if (peerErr) return jsonResp({ error: "Could not load conversation" }, 502);
    if (!peerRow) return jsonResp({ error: "User not found" }, 404);
    const peerAccount = String(peerRow.owner_account ?? "");
    if (!peerAccount || peerAccount === ownerAccount) {
      return jsonResp({ error: "Cannot open a direct message with yourself" }, 400);
    }
    const pgQuote = (v: string) => `"${v.replace(/["\\]/g, "")}"`;
    const qMe = pgQuote(ownerAccount);
    const qPeer = pgQuote(peerAccount);
    const [
      { data: tr, error: trErr },
      { data: peerTr, error: peerTrErr },
      { data: msgs, error },
    ] = await Promise.all([
      admin
        .from("ferric_dm_threads")
        .select("status")
        .eq("owner_account", ownerAccount)
        .eq("peer_account", peerAccount)
        .maybeSingle(),
      admin
        .from("ferric_dm_threads")
        .select("status")
        .eq("owner_account", peerAccount)
        .eq("peer_account", ownerAccount)
        .maybeSingle(),
      admin
        .from("ferric_messages")
        .select("*")
        .or(
          `and(sender_account.eq.${qMe},recipient_account.eq.${qPeer}),and(sender_account.eq.${qPeer},recipient_account.eq.${qMe})`,
        )
        .order("created_at", { ascending: false })
        .limit(80),
    ]);
    if (error || trErr || peerTrErr) return jsonResp({ error: "Could not load conversation" }, 502);
    const rawMsgs = (msgs ?? []) as Array<Record<string, unknown>>;
    const blockedByPeer = peerTr?.status === "blocked";
    const blockedByMe = tr?.status === "blocked";
    if ((peerRow.is_public === false && rawMsgs.length === 0) || blockedByPeer) {
      return jsonResp({ error: "User not found" }, 404);
    }
    const peerSummary = await hydrateProfileSummary(admin, peerRow as Record<string, unknown>, ownerAccount, hmacKey);
    const hasIncoming = rawMsgs.some((m) => String(m.sender_account ?? "") === peerAccount);
    const hasMine = rawMsgs.some((m) => String(m.sender_account ?? "") === ownerAccount);
    const status = tr?.status
      ? String(tr.status)
      : (hasIncoming && !hasMine && !peerSummary.is_following ? "pending" : "accepted");
    if (markRead && !blockedByMe && (rawMsgs.length > 0 || tr?.status)) {
      await admin.from("ferric_dm_threads").upsert({
        owner_account: ownerAccount,
        peer_account: peerAccount,
        status,
        last_read_at: new Date().toISOString(),
        updated_at: new Date().toISOString(),
      });
    }
    const items = rawMsgs.reverse().map((m) => {
      const isMine = String(m.sender_account ?? "") === ownerAccount;
      return {
        id: Number(m.id ?? 0),
        is_group: false,
        group_id: null,
        sender_handle: isMine ? myHandle : peerSummary.handle,
        sender_display_name: isMine ? String(myProf.display_name ?? myHandle) : peerSummary.display_name,
        recipient_handle: isMine ? peerSummary.handle : myHandle,
        recipient_display_name: isMine ? peerSummary.display_name : String(myProf.display_name ?? myHandle),
        is_mine: isMine,
        body: String(m.body ?? ""),
        track_id: m.track_id ? String(m.track_id) : null,
        track_title: m.track_title ? String(m.track_title) : null,
        track_artist: m.track_artist ? String(m.track_artist) : null,
        track_thumbnail_url: m.track_thumbnail_url ? String(m.track_thumbnail_url) : null,
        jam_room_code: m.jam_room_code ? String(m.jam_room_code) : null,
        playlist_id: m.playlist_id ? String(m.playlist_id) : null,
        playlist_title: m.playlist_title ? String(m.playlist_title) : null,
        playlist_cover_url: m.playlist_cover_url ? String(m.playlist_cover_url) : null,
        blend_friend_handle: m.blend_friend_handle ? String(m.blend_friend_handle) : null,
        blend_score: Number(m.blend_score ?? 0),
        reactions: formatReactions(m.reactions_json, ownerAccount, myHandle),
        created_at: m.created_at ? Math.floor(new Date(String(m.created_at)).getTime() / 1000) : 0,
      };
    });
    const npLine = peerSummary.now_playing_active && peerSummary.now_playing_title
      ? `Listening: ${peerSummary.now_playing_title}`
      : (peerSummary.is_friend ? `@${peerSummary.handle} · Mutual Friend` : `@${peerSummary.handle}`);
    return jsonResp({
      status,
      is_group: false,
      title: peerSummary.display_name || peerSummary.handle,
      subtitle: npLine,
      is_friend: peerSummary.is_friend,
      messages: items,
    });
  }

  if (action === "social_thread_action") {
    await ensureSocialProfile(admin, ownerAccount);
    const peerHandle = sanitizeHandle(body.peer_handle);
    const decision = typeof body.decision === "string" ? body.decision.trim().toLowerCase() : "";
    if (peerHandle.length < 3 || !["accept", "decline", "block", "unblock"].includes(decision)) {
      return jsonResp({ error: "Valid peer_handle and decision (accept/decline/block/unblock) required" }, 400);
    }
    const { data: peerRow, error: peerErr } = await admin
      .from("ferric_profiles")
      .select("owner_account, is_public")
      .eq("handle", peerHandle)
      .maybeSingle();
    if (peerErr) return jsonResp({ error: "Could not resolve peer profile" }, 502);
    if (!peerRow?.owner_account) return jsonResp({ error: "User not found" }, 404);
    const peerAccount = String(peerRow.owner_account);
    if (peerAccount === ownerAccount) {
      return jsonResp({ error: "Cannot update thread state with yourself" }, 400);
    }
    if (peerRow.is_public === false) {
      const pgQuote = (v: string) => `"${v.replace(/["\\]/g, "")}"`;
      const qMe = pgQuote(ownerAccount);
      const qPeer = pgQuote(peerAccount);
      const [{ data: existingTr, error: trErr }, { data: existingMsg, error: msgErr }] = await Promise.all([
        admin
          .from("ferric_dm_threads")
          .select("status")
          .eq("owner_account", ownerAccount)
          .eq("peer_account", peerAccount)
          .maybeSingle(),
        admin
          .from("ferric_messages")
          .select("id")
          .or(
            `and(sender_account.eq.${qMe},recipient_account.eq.${qPeer}),and(sender_account.eq.${qPeer},recipient_account.eq.${qMe})`,
          )
          .limit(1),
      ]);
      if (trErr || msgErr) {
        return jsonResp({ error: "Failed to verify thread relationship" }, 502);
      }
      let hasPriorRelationship =
        Boolean(existingTr?.status) || (Array.isArray(existingMsg) && existingMsg.length > 0);
      if (!hasPriorRelationship && decision === "block") {
        const [
          { data: followEdge, error: followErr },
          { data: myGroupRows, error: myGrpErr },
          { data: myJamRows, error: myJamErr },
        ] = await Promise.all([
          admin
            .from("ferric_follows")
            .select("follower_account")
            .eq("follower_account", ownerAccount)
            .eq("followee_account", peerAccount)
            .limit(1),
          admin.from("ferric_chat_group_members").select("group_id").eq("member_account", ownerAccount).limit(50),
          admin.from("ferric_jam_members").select("room_code").eq("member_account", ownerAccount).limit(20),
        ]);
        if (followErr || myGrpErr || myJamErr) {
          return jsonResp({ error: "Failed to verify thread relationship" }, 502);
        }
        hasPriorRelationship = Array.isArray(followEdge) && followEdge.length > 0;
        if (!hasPriorRelationship) {
          const grpIds = ((myGroupRows ?? []) as Array<Record<string, unknown>>)
            .map((r) => String(r.group_id ?? ""))
            .filter(Boolean);
          const jamCodes = ((myJamRows ?? []) as Array<Record<string, unknown>>)
            .map((r) => String(r.room_code ?? ""))
            .filter(Boolean);
          const [{ data: sharedGrp, error: sgErr }, { data: hostedJam, error: sjErr }] = await Promise.all([
            grpIds.length > 0
              ? admin
                  .from("ferric_chat_group_members")
                  .select("group_id")
                  .eq("member_account", peerAccount)
                  .in("group_id", grpIds)
                  .limit(1)
              : Promise.resolve({ data: [], error: null }),
            jamCodes.length > 0
              ? admin
                  .from("ferric_jam_rooms")
                  .select("room_code")
                  .eq("host_account", peerAccount)
                  .in("room_code", jamCodes)
                  .limit(1)
              : Promise.resolve({ data: [], error: null }),
          ]);
          if (sgErr || sjErr) return jsonResp({ error: "Failed to verify thread relationship" }, 502);
          hasPriorRelationship =
            (Array.isArray(sharedGrp) && sharedGrp.length > 0) ||
            (Array.isArray(hostedJam) && hostedJam.length > 0);
        }
      }
      if (!hasPriorRelationship) {
        return jsonResp({ error: "User not found" }, 404);
      }
    }
    const nextStatus = decision === "accept" || decision === "unblock"
      ? "accepted"
      : decision === "decline"
      ? "declined"
      : "blocked";
    const { error } = await admin.from("ferric_dm_threads").upsert({
      owner_account: ownerAccount,
      peer_account: peerAccount,
      status: nextStatus,
      last_read_at: new Date().toISOString(),
      updated_at: new Date().toISOString(),
    });
    if (error) return jsonResp({ error: "Failed to update thread state" }, 502);
    if (decision === "block") {
      await Promise.all([
        admin
          .from("ferric_follows")
          .delete()
          .eq("follower_account", ownerAccount)
          .eq("followee_account", peerAccount),
        admin
          .from("ferric_follows")
          .delete()
          .eq("follower_account", peerAccount)
          .eq("followee_account", ownerAccount),
      ]);
    }
    return jsonResp({ ok: true, status: nextStatus });
  }

  if (action === "social_message_react") {
    const myProf = await ensureSocialProfile(admin, ownerAccount);
    const myHandle = String(myProf.handle ?? "");
    const messageId = Number(body.message_id ?? 0);
    const isGroup = Boolean(body.is_group);
    const key = typeof body.reaction_key === "string" ? body.reaction_key.trim().toLowerCase() : "";
    if (!Number.isSafeInteger(messageId) || messageId <= 0 || !ALLOWED_REACTIONS.has(key)) {
      return jsonResp({ error: "Valid message_id and reaction_key required" }, 400);
    }
    if (isGroup) {
      const { data: row, error: rowErr } = await admin
        .from("ferric_group_messages")
        .select("group_id, sender_account, reactions_json")
        .eq("id", messageId)
        .maybeSingle();
      if (rowErr) return jsonResp({ error: "Could not load message" }, 502);
      if (!row) return jsonResp({ error: "Message not found" }, 404);
      const { data: mem, error: memErr } = await admin
        .from("ferric_chat_group_members")
        .select("group_id")
        .eq("group_id", row.group_id)
        .eq("member_account", ownerAccount)
        .maybeSingle();
      if (memErr) return jsonResp({ error: "Could not verify group membership" }, 502);
      if (!mem) return jsonResp({ error: "Not a member of this group" }, 403);
      const msgSender = String(row.sender_account ?? "");
      if (msgSender && msgSender !== ownerAccount && (await isBlockedBetween(admin, ownerAccount, msgSender))) {
        return jsonResp({ error: "Not authorized to react to this message" }, 403);
      }
      const { data: rpcReactions, error: rpcErr } = await admin.rpc("ferric_toggle_message_reaction", {
        p_is_group: true,
        p_message_id: messageId,
        p_reaction_key: key,
        p_actor_account: ownerAccount,
        p_actor_handle: myHandle,
      });
      if (!rpcErr) {
        if (rpcReactions === null) return jsonResp({ error: "Message not found" }, 404);
        return jsonResp({ ok: true, reactions: formatReactions(rpcReactions, ownerAccount, myHandle) });
      }
      if (!isMissingRpcError(rpcErr)) {
        return jsonResp({ error: "Failed to save reaction" }, 502);
      }
      const nextMap: Record<string, string[]> = {};
      if (row.reactions_json && typeof row.reactions_json === "object" && !Array.isArray(row.reactions_json)) {
        for (const [k, v] of Object.entries(row.reactions_json as Record<string, unknown>)) {
          if (ALLOWED_REACTIONS.has(k) && Array.isArray(v)) {
            nextMap[k] = v.filter((x): x is string => typeof x === "string");
          }
        }
      }
      const list = nextMap[key] ?? [];
      const alreadyReacted = list.includes(ownerAccount) || (myHandle.length > 0 && list.includes(myHandle));
      if (alreadyReacted) {
        nextMap[key] = list.filter((h) => h !== ownerAccount && h !== myHandle);
        if (nextMap[key].length === 0) delete nextMap[key];
      } else {
        nextMap[key] = [...list.slice(-30), ownerAccount];
      }
      const { error: updErr } = await admin.from("ferric_group_messages").update({ reactions_json: nextMap }).eq("id", messageId);
      if (updErr) return jsonResp({ error: "Failed to save reaction" }, 502);
      return jsonResp({ ok: true, reactions: formatReactions(nextMap, ownerAccount, myHandle) });
    } else {
      const { data: row, error: rowErr } = await admin
        .from("ferric_messages")
        .select("sender_account, recipient_account, reactions_json")
        .eq("id", messageId)
        .maybeSingle();
      if (rowErr) return jsonResp({ error: "Could not load message" }, 502);
      if (!row) return jsonResp({ error: "Message not found" }, 404);
      if (row.sender_account !== ownerAccount && row.recipient_account !== ownerAccount) {
        return jsonResp({ error: "Not authorized to react to this message" }, 403);
      }
      const otherAccount = row.sender_account === ownerAccount
        ? String(row.recipient_account ?? "")
        : String(row.sender_account ?? "");
      const [blocked, { data: otherTr, error: otherTrErr }] = await Promise.all([
        isBlockedBetween(admin, ownerAccount, otherAccount),
        admin
          .from("ferric_dm_threads")
          .select("status")
          .eq("owner_account", otherAccount)
          .eq("peer_account", ownerAccount)
          .maybeSingle(),
      ]);
      if (otherTrErr) return jsonResp({ error: "Could not verify conversation state" }, 502);
      if (blocked || otherTr?.status === "declined") {
        return jsonResp({ error: "Not authorized to react to this message" }, 403);
      }
      const { data: rpcReactions, error: rpcErr } = await admin.rpc("ferric_toggle_message_reaction", {
        p_is_group: false,
        p_message_id: messageId,
        p_reaction_key: key,
        p_actor_account: ownerAccount,
        p_actor_handle: myHandle,
      });
      if (!rpcErr) {
        if (rpcReactions === null) return jsonResp({ error: "Message not found" }, 404);
        return jsonResp({ ok: true, reactions: formatReactions(rpcReactions, ownerAccount, myHandle) });
      }
      if (!isMissingRpcError(rpcErr)) {
        return jsonResp({ error: "Failed to save reaction" }, 502);
      }
      const nextMap: Record<string, string[]> = {};
      if (row.reactions_json && typeof row.reactions_json === "object" && !Array.isArray(row.reactions_json)) {
        for (const [k, v] of Object.entries(row.reactions_json as Record<string, unknown>)) {
          if (ALLOWED_REACTIONS.has(k) && Array.isArray(v)) {
            nextMap[k] = v.filter((x): x is string => typeof x === "string");
          }
        }
      }
      const list = nextMap[key] ?? [];
      const alreadyReacted = list.includes(ownerAccount) || (myHandle.length > 0 && list.includes(myHandle));
      if (alreadyReacted) {
        nextMap[key] = list.filter((h) => h !== ownerAccount && h !== myHandle);
        if (nextMap[key].length === 0) delete nextMap[key];
      } else {
        nextMap[key] = [...list.slice(-30), ownerAccount];
      }
      const { error: updErr } = await admin.from("ferric_messages").update({ reactions_json: nextMap }).eq("id", messageId);
      if (updErr) return jsonResp({ error: "Failed to save reaction" }, 502);
      return jsonResp({ ok: true, reactions: formatReactions(nextMap, ownerAccount, myHandle) });
    }
  }

  if (action === "social_group_create") {
    const myProf = await ensureSocialProfile(admin, ownerAccount);
    const name = typeof body.name === "string" ? body.name.trim().slice(0, 80) : "";
    if (!name) return jsonResp({ error: "Group name required" }, 400);
    const { count: myGroupCount, error: myGroupCountErr } = await admin
      .from("ferric_chat_group_members")
      .select("group_id", { count: "exact", head: true })
      .eq("member_account", ownerAccount);
    if (myGroupCountErr) return jsonResp({ error: "Could not verify group limit" }, 502);
    if ((myGroupCount ?? 0) >= 30) {
      return jsonResp({ error: "Group chat limit (30) reached" }, 400);
    }
    const rawHandles = Array.isArray(body.member_handles) ? body.member_handles : [];
    const cleanHandles = [...new Set(rawHandles.map((h) => sanitizeHandle(h)).filter((h) => h.length >= 3))].slice(0, 11);
    const { data: memberRows, error: memberRowsErr } = cleanHandles.length > 0
      ? await admin.from("ferric_profiles").select("owner_account, handle, is_public").in("handle", cleanHandles)
      : { data: [], error: null };
    if (memberRowsErr) return jsonResp({ error: "Could not resolve group members" }, 502);
    const candidateAccs = [...new Set(
      ((memberRows ?? []) as Array<Record<string, unknown>>)
        .map((r) => String(r.owner_account ?? ""))
        .filter((acc) => acc && acc !== ownerAccount),
    )];
    const [{ data: myFollowers, error: followersErr }, blockedSet] = await Promise.all([
      candidateAccs.length > 0
        ? admin
            .from("ferric_follows")
            .select("follower_account")
            .eq("followee_account", ownerAccount)
            .in("follower_account", candidateAccs)
        : Promise.resolve({ data: [], error: null }),
      loadBlockedPeersForCandidates(admin, ownerAccount, candidateAccs),
    ]);
    if (followersErr) return jsonResp({ error: "Could not verify group member permissions" }, 502);
    const followerSet = new Set<string>(
      ((myFollowers ?? []) as Array<Record<string, unknown>>)
        .map((r) => String(r.follower_account ?? ""))
        .filter(Boolean),
    );
    const memberAccounts = new Set<string>([ownerAccount]);
    const memberHandles: string[] = [String(myProf.handle ?? "")];
    for (const r of (memberRows ?? []) as Array<Record<string, unknown>>) {
      const acc = String(r.owner_account ?? "");
      const h = String(r.handle ?? "");
      if (
        acc &&
        r.is_public !== false &&
        !blockedSet.has(acc) &&
        followerSet.has(acc) &&
        !memberAccounts.has(acc)
      ) {
        let crossBlocked = false;
        for (const existingAcc of memberAccounts) {
          if (existingAcc !== ownerAccount && (await isBlockedBetween(admin, existingAcc, acc))) {
            crossBlocked = true;
            break;
          }
        }
        if (!crossBlocked) {
          memberAccounts.add(acc);
          if (h) memberHandles.push(h);
        }
      }
    }
    const groupId = generateGroupId();
    const nowIso = new Date().toISOString();
    const { error } = await admin.from("ferric_chat_groups").insert({
      group_id: groupId,
      name,
      creator_account: ownerAccount,
      created_at: nowIso,
      updated_at: nowIso,
    });
    if (error) return jsonResp({ error: "Could not create group chat" }, 502);
    const { error: memErr } = await admin.from("ferric_chat_group_members").insert(
      [...memberAccounts].map((acc) => ({
        group_id: groupId,
        member_account: acc,
        last_read_at: acc === ownerAccount ? nowIso : "1970-01-01T00:00:00Z",
      })),
    );
    if (memErr) {
      await admin.from("ferric_chat_groups").delete().eq("group_id", groupId);
      return jsonResp({ error: "Could not add group members" }, 502);
    }
    return jsonResp({
      group: {
        group_id: groupId,
        name,
        member_handles: memberHandles,
        member_count: memberAccounts.size,
        unread_count: 0,
        last_message_preview: "Group created",
        last_message_at: Math.floor(Date.now() / 1000),
      },
    });
  }

  if (action === "social_group_add_member") {
    await ensureSocialProfile(admin, ownerAccount);
    const groupId = typeof body.group_id === "string" ? body.group_id.trim().slice(0, 64) : "";
    const handle = sanitizeHandle(body.member_handle);
    if (!groupId || handle.length < 3) return jsonResp({ error: "group_id and member_handle required" }, 400);
    const [{ data: isMem, error: isMemErr }, { data: existingMems, error: existingMemsErr }] = await Promise.all([
      admin
        .from("ferric_chat_group_members")
        .select("group_id")
        .eq("group_id", groupId)
        .eq("member_account", ownerAccount)
        .maybeSingle(),
      admin
        .from("ferric_chat_group_members")
        .select("member_account")
        .eq("group_id", groupId)
        .limit(16),
    ]);
    if (isMemErr || existingMemsErr) return jsonResp({ error: "Could not verify group state" }, 502);
    if (!isMem) return jsonResp({ error: "Not a member of this group" }, 403);
    const curMembers = ((existingMems ?? []) as Array<Record<string, unknown>>)
      .map((m) => String(m.member_account ?? ""))
      .filter(Boolean);
    if (curMembers.length >= 12) return jsonResp({ error: "Group limit (12 members) reached" }, 400);
    const { data: target, error: targetErr } = await admin
      .from("ferric_profiles")
      .select("owner_account, is_public")
      .eq("handle", handle)
      .maybeSingle();
    if (targetErr) return jsonResp({ error: "Could not look up user" }, 502);
    if (!target?.owner_account || target.is_public === false) {
      return jsonResp({ error: "User handle not found" }, 404);
    }
    const targetAcc = String(target.owner_account);
    const { data: targetFollowsCaller, error: followErr } = await admin
      .from("ferric_follows")
      .select("follower_account")
      .eq("follower_account", targetAcc)
      .eq("followee_account", ownerAccount)
      .maybeSingle();
    if (followErr) return jsonResp({ error: "Could not verify follower status" }, 502);
    if (!targetFollowsCaller) {
      return jsonResp({ error: "User must follow you before you can add them to a group" }, 403);
    }
    for (const memAcc of curMembers) {
      if (await isBlockedBetween(admin, memAcc, targetAcc)) {
        return jsonResp({ error: "User handle not found" }, 404);
      }
    }
    const { count: targetGroupCount, error: targetGroupCountErr } = await admin
      .from("ferric_chat_group_members")
      .select("group_id", { count: "exact", head: true })
      .eq("member_account", targetAcc);
    if (targetGroupCountErr) return jsonResp({ error: "Could not verify user group limit" }, 502);
    if ((targetGroupCount ?? 0) >= 30) {
      return jsonResp({ error: "User has reached the maximum number of group chats" }, 400);
    }
    const { error: addErr } = await admin.from("ferric_chat_group_members").upsert({
      group_id: groupId,
      member_account: targetAcc,
    });
    if (addErr) return jsonResp({ error: "Could not add member to group" }, 502);
    return jsonResp({ ok: true });
  }

  if (action === "social_group_leave") {
    const groupId = typeof body.group_id === "string" ? body.group_id.trim().slice(0, 64) : "";
    if (!groupId) return jsonResp({ error: "group_id required" }, 400);
    const [{ data: callerMem, error: callerMemErr }, { data: grp, error: grpErr }] = await Promise.all([
      admin
        .from("ferric_chat_group_members")
        .select("group_id")
        .eq("group_id", groupId)
        .eq("member_account", ownerAccount)
        .maybeSingle(),
      admin
        .from("ferric_chat_groups")
        .select("creator_account")
        .eq("group_id", groupId)
        .maybeSingle(),
    ]);
    if (callerMemErr || grpErr) return jsonResp({ error: "Could not verify group membership" }, 502);
    if (!callerMem) return jsonResp({ error: "Not a member of this group" }, 403);
    const { error: delErr } = await admin
      .from("ferric_chat_group_members")
      .delete()
      .eq("group_id", groupId)
      .eq("member_account", ownerAccount);
    if (delErr) return jsonResp({ error: "Could not leave group" }, 502);
    const { data: remRows, error: remErr } = await admin
      .from("ferric_chat_group_members")
      .select("member_account")
      .eq("group_id", groupId)
      .order("joined_at", { ascending: true })
      .limit(1);
    if (remErr) return jsonResp({ error: "Could not check remaining group members" }, 502);
    const nextCreator = Array.isArray(remRows) && remRows.length > 0
      ? String((remRows[0] as Record<string, unknown>).member_account ?? "")
      : "";
    if (!nextCreator) {
      const { error: delGrpErr } = await admin.from("ferric_chat_groups").delete().eq("group_id", groupId);
      if (delGrpErr) return jsonResp({ error: "Could not delete empty group" }, 502);
    } else if (grp && String(grp.creator_account ?? "") === ownerAccount) {
      const { error: transferErr } = await admin
        .from("ferric_chat_groups")
        .update({ creator_account: nextCreator, updated_at: new Date().toISOString() })
        .eq("group_id", groupId);
      if (transferErr) return jsonResp({ error: "Could not transfer group ownership" }, 502);
    }
    return jsonResp({ ok: true });
  }

  if (action === "social_group_rename") {
    await ensureSocialProfile(admin, ownerAccount);
    const groupId = typeof body.group_id === "string" ? body.group_id.trim().slice(0, 64) : "";
    const name = typeof body.name === "string" ? body.name.trim().slice(0, 80) : "";
    if (!groupId || name.length < 2) {
      return jsonResp({ error: "group_id and name (2+ chars) required" }, 400);
    }
    const { data: isMem, error: isMemErr } = await admin
      .from("ferric_chat_group_members")
      .select("group_id")
      .eq("group_id", groupId)
      .eq("member_account", ownerAccount)
      .maybeSingle();
    if (isMemErr) return jsonResp({ error: "Could not verify group membership" }, 502);
    if (!isMem) return jsonResp({ error: "Not a member of this group" }, 403);
    const { error } = await admin
      .from("ferric_chat_groups")
      .update({ name, updated_at: new Date().toISOString() })
      .eq("group_id", groupId);
    if (error) return jsonResp({ error: "Could not rename group" }, 502);
    return jsonResp({ ok: true });
  }

  if (action === "social_group_remove_member") {
    await ensureSocialProfile(admin, ownerAccount);
    const groupId = typeof body.group_id === "string" ? body.group_id.trim().slice(0, 64) : "";
    const handle = sanitizeHandle(body.member_handle);
    if (!groupId || handle.length < 3) {
      return jsonResp({ error: "group_id and member_handle required" }, 400);
    }
    const [
      { data: grp, error: grpErr },
      { data: callerMem, error: callerErr },
      { data: target, error: targetErr },
    ] = await Promise.all([
      admin.from("ferric_chat_groups").select("creator_account").eq("group_id", groupId).maybeSingle(),
      admin.from("ferric_chat_group_members").select("group_id").eq("group_id", groupId).eq("member_account", ownerAccount).maybeSingle(),
      admin.from("ferric_profiles").select("owner_account").eq("handle", handle).maybeSingle(),
    ]);
    if (grpErr || callerErr || targetErr) return jsonResp({ error: "Could not verify group state" }, 502);
    if (!callerMem) return jsonResp({ error: "Not a member of this group" }, 403);
    if (!grp) return jsonResp({ error: "Group not found" }, 404);
    if (!target?.owner_account) return jsonResp({ error: "Member not found" }, 404);
    const targetAcc = String(target.owner_account);
    const { data: targetMem, error: targetMemErr } = await admin
      .from("ferric_chat_group_members")
      .select("member_account")
      .eq("group_id", groupId)
      .eq("member_account", targetAcc)
      .maybeSingle();
    if (targetMemErr) return jsonResp({ error: "Could not verify target membership" }, 502);
    if (!targetMem) return jsonResp({ error: "Member not found" }, 404);
    if (String(grp.creator_account) !== ownerAccount && targetAcc !== ownerAccount) {
      return jsonResp({ error: "Only the group creator can remove other members" }, 403);
    }
    const { error } = await admin
      .from("ferric_chat_group_members")
      .delete()
      .eq("group_id", groupId)
      .eq("member_account", targetAcc);
    if (error) return jsonResp({ error: "Could not remove member" }, 502);
    const { data: remRows, error: remErr } = await admin
      .from("ferric_chat_group_members")
      .select("member_account")
      .eq("group_id", groupId)
      .order("joined_at", { ascending: true })
      .limit(1);
    if (remErr) return jsonResp({ error: "Could not check remaining group members" }, 502);
    const nextCreator = Array.isArray(remRows) && remRows.length > 0
      ? String((remRows[0] as Record<string, unknown>).member_account ?? "")
      : "";
    if (!nextCreator) {
      const { error: delGrpErr } = await admin.from("ferric_chat_groups").delete().eq("group_id", groupId);
      if (delGrpErr) return jsonResp({ error: "Could not delete empty group" }, 502);
    } else if (String(grp.creator_account) === targetAcc) {
      const { error: transferErr } = await admin
        .from("ferric_chat_groups")
        .update({ creator_account: nextCreator, updated_at: new Date().toISOString() })
        .eq("group_id", groupId);
      if (transferErr) return jsonResp({ error: "Could not transfer group ownership" }, 502);
    }
    return jsonResp({ ok: true });
  }

  if (action === "social_group_delete") {
    await ensureSocialProfile(admin, ownerAccount);
    const groupId = typeof body.group_id === "string" ? body.group_id.trim().slice(0, 64) : "";
    if (!groupId) return jsonResp({ error: "group_id required" }, 400);
    const [{ data: grp, error: grpErr }, { data: callerMem, error: callerErr }] = await Promise.all([
      admin.from("ferric_chat_groups").select("creator_account").eq("group_id", groupId).maybeSingle(),
      admin.from("ferric_chat_group_members").select("group_id").eq("group_id", groupId).eq("member_account", ownerAccount).maybeSingle(),
    ]);
    if (grpErr || callerErr) return jsonResp({ error: "Could not verify group state" }, 502);
    if (!callerMem) return jsonResp({ error: "Not a member of this group" }, 403);
    if (!grp) return jsonResp({ error: "Group not found" }, 404);
    if (String(grp.creator_account) !== ownerAccount) {
      return jsonResp({ error: "Only the group creator can delete this group" }, 403);
    }
    const { error } = await admin.from("ferric_chat_groups").delete().eq("group_id", groupId);
    if (error) return jsonResp({ error: "Could not delete group" }, 502);
    return jsonResp({ ok: true });
  }

  if (action === "social_message_edit") {
    await ensureSocialProfile(admin, ownerAccount);
    const messageId = typeof body.message_id === "number" ? body.message_id : Number(body.message_id);
    const isGroup = body.is_group === true;
    const nextBody = typeof body.body === "string" ? body.body.trim().slice(0, 400) : "";
    if (!Number.isSafeInteger(messageId) || messageId <= 0 || !nextBody) {
      return jsonResp({ error: "Valid message_id and non-empty body required" }, 400);
    }
    const table = isGroup ? "ferric_group_messages" : "ferric_messages";
    const selectCols = isGroup ? "id, sender_account, group_id" : "id, sender_account, recipient_account";
    const { data: existing, error: existingErr } = await admin
      .from(table)
      .select(selectCols)
      .eq("id", messageId)
      .maybeSingle();
    if (existingErr) return jsonResp({ error: "Could not load message" }, 502);
    if (!existing) return jsonResp({ error: "Message not found" }, 404);
    const existingRec = existing as Record<string, unknown>;
    if (String(existingRec.sender_account) !== ownerAccount) {
      return jsonResp({ error: "You can only edit your own messages" }, 403);
    }
    if (isGroup) {
      const { data: mem, error: memErr } = await admin
        .from("ferric_chat_group_members")
        .select("group_id")
        .eq("group_id", String(existingRec.group_id ?? ""))
        .eq("member_account", ownerAccount)
        .maybeSingle();
      if (memErr) return jsonResp({ error: "Could not verify group membership" }, 502);
      if (!mem) return jsonResp({ error: "Not a member of this group" }, 403);
    } else {
      const recipientAcc = String(existingRec.recipient_account ?? "");
      const [blocked, { data: recTr, error: recTrErr }] = await Promise.all([
        isBlockedBetween(admin, ownerAccount, recipientAcc),
        admin
          .from("ferric_dm_threads")
          .select("status")
          .eq("owner_account", recipientAcc)
          .eq("peer_account", ownerAccount)
          .maybeSingle(),
      ]);
      if (recTrErr) return jsonResp({ error: "Could not verify conversation state" }, 502);
      if (blocked || recTr?.status === "declined") {
        return jsonResp({ error: "You cannot edit messages in this conversation" }, 403);
      }
    }
    const { error } = await admin
      .from(table)
      .update({ body: nextBody })
      .eq("id", messageId)
      .eq("sender_account", ownerAccount);
    if (error) return jsonResp({ error: "Could not edit message" }, 502);
    return jsonResp({ ok: true });
  }

  if (action === "social_message_delete") {
    await ensureSocialProfile(admin, ownerAccount);
    const messageId = typeof body.message_id === "number" ? body.message_id : Number(body.message_id);
    const isGroup = body.is_group === true;
    if (!Number.isSafeInteger(messageId) || messageId <= 0) {
      return jsonResp({ error: "Valid message_id required" }, 400);
    }
    const table = isGroup ? "ferric_group_messages" : "ferric_messages";
    const selectCols = isGroup ? "id, sender_account, group_id" : "id, sender_account, recipient_account";
    const { data: existing, error: existingErr } = await admin
      .from(table)
      .select(selectCols)
      .eq("id", messageId)
      .maybeSingle();
    if (existingErr) return jsonResp({ error: "Could not load message" }, 502);
    if (!existing) return jsonResp({ error: "Message not found" }, 404);
    const existingRec = existing as Record<string, unknown>;
    if (String(existingRec.sender_account) !== ownerAccount) {
      return jsonResp({ error: "You can only delete your own messages" }, 403);
    }
    if (isGroup) {
      const { data: mem, error: memErr } = await admin
        .from("ferric_chat_group_members")
        .select("group_id")
        .eq("group_id", String(existingRec.group_id ?? ""))
        .eq("member_account", ownerAccount)
        .maybeSingle();
      if (memErr) return jsonResp({ error: "Could not verify group membership" }, 502);
      if (!mem) return jsonResp({ error: "Not a member of this group" }, 403);
    } else {
      const recipientAcc = String(existingRec.recipient_account ?? "");
      const [blocked, { data: recTr, error: recTrErr }] = await Promise.all([
        isBlockedBetween(admin, ownerAccount, recipientAcc),
        admin
          .from("ferric_dm_threads")
          .select("status")
          .eq("owner_account", recipientAcc)
          .eq("peer_account", ownerAccount)
          .maybeSingle(),
      ]);
      if (recTrErr) return jsonResp({ error: "Could not verify conversation state" }, 502);
      if (blocked || recTr?.status === "declined") {
        return jsonResp({ error: "You cannot delete messages in this conversation" }, 403);
      }
    }
    const { error } = await admin
      .from(table)
      .delete()
      .eq("id", messageId)
      .eq("sender_account", ownerAccount);
    if (error) return jsonResp({ error: "Could not delete message" }, 502);
    return jsonResp({ ok: true });
  }

  if (action === "social_messages_list") {
    const myProf = await ensureSocialProfile(admin, ownerAccount);
    const myHandle = String(myProf.handle ?? "");
    const rawPeerHandle = typeof body.peer_handle === "string" ? body.peer_handle.trim() : "";
    const peerHandle = sanitizeHandle(rawPeerHandle);
    let peerAccount = "";
    if (peerHandle.length >= 3) {
      const { data: p, error: pErr } = await admin.from("ferric_profiles").select("owner_account").eq("handle", peerHandle).maybeSingle();
      if (pErr) return jsonResp({ error: "Could not load messages" }, 502);
      peerAccount = p?.owner_account ? String(p.owner_account) : "";
      if (!peerAccount) {
        return jsonResp({ messages: [] });
      }
    } else if (rawPeerHandle.length > 0) {
      return jsonResp({ messages: [] });
    }
    if (peerAccount && (await isBlockedBetween(admin, ownerAccount, peerAccount))) {
      return jsonResp({ messages: [] });
    }
    const pgQuote = (v: string) => `"${v.replace(/["\\]/g, "")}"`;
    const qMe = pgQuote(ownerAccount);
    let query = admin
      .from("ferric_messages")
      .select("*")
      .or(`sender_account.eq.${qMe},recipient_account.eq.${qMe}`)
      .order("created_at", { ascending: false })
      .limit(50);
    if (peerAccount) {
      const qPeer = pgQuote(peerAccount);
      query = admin
        .from("ferric_messages")
        .select("*")
        .or(
          `and(sender_account.eq.${qMe},recipient_account.eq.${qPeer}),and(sender_account.eq.${qPeer},recipient_account.eq.${qMe})`,
        )
        .order("created_at", { ascending: false })
        .limit(50);
    }
    const { data: msgs, error } = await query;
    if (error) return jsonResp({ error: "Could not load messages" }, 502);
    const rawMsgRows = (msgs ?? []) as Array<Record<string, unknown>>;
    const otherPeers = peerAccount
      ? []
      : rawMsgRows
          .map((m) => {
            const s = String(m.sender_account ?? "");
            const r = String(m.recipient_account ?? "");
            return s === ownerAccount ? r : s;
          })
          .filter(Boolean);
    const blockedPeers = peerAccount
      ? new Set<string>()
      : await loadBlockedPeersForCandidates(admin, ownerAccount, otherPeers);
    const visibleMsgs = rawMsgRows.filter((m) => {
      if (blockedPeers.size === 0) return true;
      const s = String(m.sender_account ?? "");
      const r = String(m.recipient_account ?? "");
      const other = s === ownerAccount ? r : s;
      return !blockedPeers.has(other);
    });
    const accountIds = new Set<string>();
    for (const m of visibleMsgs) {
      accountIds.add(String(m.sender_account ?? ""));
      accountIds.add(String(m.recipient_account ?? ""));
    }
    const { data: profs, error: profsErr } = accountIds.size > 0
      ? await admin.from("ferric_profiles").select("owner_account, handle, display_name, avatar_url").in("owner_account", [...accountIds])
      : { data: [], error: null };
    if (profsErr) return jsonResp({ error: "Could not load message profiles" }, 502);
    const pmap = new Map<string, Record<string, unknown>>();
    for (const p of (profs ?? []) as Array<Record<string, unknown>>) {
      pmap.set(String(p.owner_account ?? ""), p);
    }
    const items = visibleMsgs.map((m) => {
      const sp = pmap.get(String(m.sender_account ?? ""));
      const rp = pmap.get(String(m.recipient_account ?? ""));
      return {
        id: Number(m.id ?? 0),
        is_group: false,
        group_id: null,
        sender_handle: String(sp?.handle ?? ""),
        sender_display_name: String(sp?.display_name ?? ""),
        recipient_handle: String(rp?.handle ?? ""),
        recipient_display_name: String(rp?.display_name ?? ""),
        is_mine: String(m.sender_account ?? "") === ownerAccount,
        body: String(m.body ?? ""),
        track_id: m.track_id ? String(m.track_id) : null,
        track_title: m.track_title ? String(m.track_title) : null,
        track_artist: m.track_artist ? String(m.track_artist) : null,
        track_thumbnail_url: m.track_thumbnail_url ? String(m.track_thumbnail_url) : null,
        jam_room_code: m.jam_room_code ? String(m.jam_room_code) : null,
        playlist_id: m.playlist_id ? String(m.playlist_id) : null,
        playlist_title: m.playlist_title ? String(m.playlist_title) : null,
        playlist_cover_url: m.playlist_cover_url ? String(m.playlist_cover_url) : null,
        blend_friend_handle: m.blend_friend_handle ? String(m.blend_friend_handle) : null,
        blend_score: Number(m.blend_score ?? 0),
        reactions: formatReactions(m.reactions_json, ownerAccount, myHandle),
        created_at: m.created_at ? Math.floor(new Date(String(m.created_at)).getTime() / 1000) : 0,
      };
    });
    return jsonResp({ messages: items });
  }

  if (action === "social_message_send") {
    await ensureSocialProfile(admin, ownerAccount);
    const groupId = typeof body.group_id === "string" ? body.group_id.trim().slice(0, 64) : "";
    const msgBody = typeof body.body === "string" ? body.body.trim().slice(0, 400) : "";
    const trackId = typeof body.track_id === "string" ? body.track_id.trim().slice(0, 256) : "";
    const trackTitle = typeof body.track_title === "string" ? body.track_title.trim().slice(0, 256) : "";
    const trackArtist = typeof body.track_artist === "string" ? body.track_artist.trim().slice(0, 256) : "";
    const trackThumb = sanitizeHttpsUrl(body.track_thumbnail_url);
    const jamCode = typeof body.jam_room_code === "string"
      ? body.jam_room_code.trim().toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6)
      : "";
    const playlistId = typeof body.playlist_id === "string" ? body.playlist_id.trim().slice(0, 96) : "";
    const playlistTitle = typeof body.playlist_title === "string" ? body.playlist_title.trim().slice(0, 120) : "";
    const playlistCover = sanitizeHttpsUrl(body.playlist_cover_url);
    const blendHandle = sanitizeHandle(body.blend_friend_handle);
    const blendScore = Math.max(0, Math.min(100, Math.floor(Number(body.blend_score ?? 0) || 0)));

    if (!msgBody && !trackId && jamCode.length !== 6 && !playlistId && !blendHandle) {
      return jsonResp({ error: "Message text, track drop, playlist, Blend, or Jam invite required" }, 400);
    }

    const nowIso = new Date().toISOString();
    if (groupId) {
      const { data: mem, error: memErr } = await admin
        .from("ferric_chat_group_members")
        .select("group_id")
        .eq("group_id", groupId)
        .eq("member_account", ownerAccount)
        .maybeSingle();
      if (memErr) return jsonResp({ error: "Could not verify group membership" }, 502);
      if (!mem) return jsonResp({ error: "Not a member of this group" }, 403);
      const { error } = await admin.from("ferric_group_messages").insert({
        group_id: groupId,
        sender_account: ownerAccount,
        body: msgBody,
        track_id: trackId,
        track_title: trackTitle,
        track_artist: trackArtist,
        track_thumbnail_url: trackThumb,
        jam_room_code: jamCode.length === 6 ? jamCode : "",
        playlist_id: playlistId,
        playlist_title: playlistTitle,
        playlist_cover_url: playlistCover,
        blend_friend_handle: blendHandle,
        blend_score: blendScore,
      });
      if (error) return jsonResp({ error: "Failed to send group message" }, 502);
      await Promise.all([
        admin.from("ferric_chat_groups").update({ updated_at: nowIso }).eq("group_id", groupId),
        admin
          .from("ferric_chat_group_members")
          .update({ last_read_at: nowIso })
          .eq("group_id", groupId)
          .eq("member_account", ownerAccount),
      ]);
      return jsonResp({ ok: true });
    }

    const recipientHandle = sanitizeHandle(body.recipient_handle);
    if (recipientHandle.length < 3) {
      return jsonResp({ error: "Valid recipient handle required" }, 400);
    }
    const { data: p, error: pErr } = await admin
      .from("ferric_profiles")
      .select("owner_account, is_public")
      .eq("handle", recipientHandle)
      .maybeSingle();
    if (pErr) return jsonResp({ error: "Could not look up recipient" }, 502);
    const recipientAccount = p?.owner_account ? String(p.owner_account) : "";
    const recipientIsPublic = p?.is_public !== false;
    if (!recipientAccount) {
      return jsonResp({ error: "Recipient not found" }, 404);
    }
    if (recipientAccount === ownerAccount) {
      return jsonResp({ error: "Cannot message yourself" }, 400);
    }

    const [
      { data: recThread, error: recThreadErr },
      { data: myThread, error: myThreadErr },
      { data: recFollowsSender, error: recFollowsErr },
    ] = await Promise.all([
      admin
        .from("ferric_dm_threads")
        .select("status")
        .eq("owner_account", recipientAccount)
        .eq("peer_account", ownerAccount)
        .maybeSingle(),
      admin
        .from("ferric_dm_threads")
        .select("status")
        .eq("owner_account", ownerAccount)
        .eq("peer_account", recipientAccount)
        .maybeSingle(),
      admin
        .from("ferric_follows")
        .select("follower_account")
        .eq("follower_account", recipientAccount)
        .eq("followee_account", ownerAccount)
        .maybeSingle(),
    ]);
    if (recThreadErr || myThreadErr || recFollowsErr) {
      return jsonResp({ error: "Could not verify message permissions" }, 502);
    }
    if (recThread?.status === "blocked" || myThread?.status === "blocked") {
      return jsonResp({ error: "Recipient not found" }, 404);
    }
    if (!recipientIsPublic && recThread?.status !== "accepted") {
      return jsonResp({ error: "Recipient not found" }, 404);
    }
    if (recThread?.status === "declined") {
      return jsonResp({ error: "Message request was declined" }, 403);
    }
    const isPendingRequest = recThread?.status !== "accepted" && !recFollowsSender;
    if (isPendingRequest) {
      const { count: pendingMsgCount, error: pendingMsgErr } = await admin
        .from("ferric_messages")
        .select("id", { count: "exact", head: true })
        .eq("sender_account", ownerAccount)
        .eq("recipient_account", recipientAccount);
      if (pendingMsgErr) return jsonResp({ error: "Could not verify message request limit" }, 502);
      if ((pendingMsgCount ?? 0) >= 5) {
        return jsonResp(
          { error: "Wait for this user to accept your message request before sending more messages" },
          429,
        );
      }
    }
    const { error } = await admin.from("ferric_messages").insert({
      sender_account: ownerAccount,
      recipient_account: recipientAccount,
      body: msgBody,
      track_id: trackId,
      track_title: trackTitle,
      track_artist: trackArtist,
      track_thumbnail_url: trackThumb,
      jam_room_code: jamCode.length === 6 ? jamCode : "",
      playlist_id: playlistId,
      playlist_title: playlistTitle,
      playlist_cover_url: playlistCover,
      blend_friend_handle: blendHandle,
      blend_score: blendScore,
    });
    if (error) return jsonResp({ error: "Failed to send message" }, 502);

    const recipientStatus = recThread?.status === "accepted" || Boolean(recFollowsSender)
      ? "accepted"
      : "pending";
    await Promise.all([
      admin.from("ferric_dm_threads").upsert({
        owner_account: ownerAccount,
        peer_account: recipientAccount,
        status: "accepted",
        last_read_at: nowIso,
        updated_at: nowIso,
      }),
      recThread
        ? admin
            .from("ferric_dm_threads")
            .update({ status: recipientStatus, updated_at: nowIso })
            .eq("owner_account", recipientAccount)
            .eq("peer_account", ownerAccount)
            .neq("status", "blocked")
            .neq("status", "declined")
        : admin.from("ferric_dm_threads").upsert(
            {
              owner_account: recipientAccount,
              peer_account: ownerAccount,
              status: recipientStatus,
              updated_at: nowIso,
            },
            { onConflict: "owner_account,peer_account", ignoreDuplicates: true },
          ),
    ]);
    return jsonResp({ ok: true });
  }

  if (action === "social_jam_create") {
    const prof = await ensureSocialProfile(admin, ownerAccount);
    const roomName = typeof body.room_name === "string" && body.room_name.trim()
      ? body.room_name.trim().slice(0, 80)
      : `${String(prof.display_name || prof.handle)}'s Jam`;
    // Prune expired rooms for this host and cap active rooms to 3 per host
    const expiryIso = new Date(Date.now() - 6 * 3600_000).toISOString();
    await admin
      .from("ferric_jam_rooms")
      .delete()
      .eq("host_account", ownerAccount)
      .lt("updated_at", expiryIso);
    const { data: hostRooms, error: hostRoomsErr } = await admin
      .from("ferric_jam_rooms")
      .select("room_code")
      .eq("host_account", ownerAccount)
      .order("updated_at", { ascending: true })
      .limit(10);
    if (hostRoomsErr) return jsonResp({ error: "Could not check existing Jam rooms" }, 502);
    if (Array.isArray(hostRooms) && hostRooms.length >= 3) {
      const oldestCodes = hostRooms
        .slice(0, hostRooms.length - 2)
        .map((r) => String((r as Record<string, unknown>).room_code ?? ""))
        .filter(Boolean);
      if (oldestCodes.length > 0) {
        await admin.from("ferric_jam_rooms").delete().in("room_code", oldestCodes);
      }
    }
    const cleanTrackId = typeof body.track_id === "string" ? body.track_id.trim().slice(0, 256) : "";
    const cleanTitle = typeof body.title === "string" ? body.title.trim().slice(0, 256) : "";
    const cleanArtist = typeof body.artist === "string" ? body.artist.trim().slice(0, 256) : "";
    const cleanAlbum = typeof body.album === "string" ? body.album.trim().slice(0, 256) : "";
    const cleanThumb = sanitizeHttpsUrl(body.thumbnail_url);
    const cleanPosMs = clampIntMs(body.position_ms);
    let roomCode = "";
    for (let i = 0; i < 5; i++) {
      const candidate = generateJamCode();
      const { error } = await admin.from("ferric_jam_rooms").insert({
        room_code: candidate,
        host_account: ownerAccount,
        room_name: roomName,
        track_id: cleanTrackId,
        title: cleanTitle,
        artist: cleanArtist,
        album: cleanAlbum,
        thumbnail_url: cleanThumb,
        is_playing: Boolean(body.is_playing),
        position_ms: cleanPosMs,
        allow_guest_control: Boolean(body.allow_guest_control),
        position_updated_at: new Date().toISOString(),
        updated_at: new Date().toISOString(),
      });
      if (!error) {
        roomCode = candidate;
        break;
      }
    }
    if (!roomCode) return jsonResp({ error: "Could not allocate Jam room code" }, 502);
    const { error: hostMemErr } = await admin.from("ferric_jam_members").upsert({
      room_code: roomCode,
      member_account: ownerAccount,
      last_seen_at: new Date().toISOString(),
    });
    if (hostMemErr) {
      await admin.from("ferric_jam_rooms").delete().eq("room_code", roomCode);
      return jsonResp({ error: "Could not register Jam host membership" }, 502);
    }
    return jsonResp({
      room_code: roomCode,
      room_name: roomName,
      host_handle: String(prof.handle ?? ""),
      host_display_name: String(prof.display_name ?? ""),
      is_host: true,
      allow_guest_control: Boolean(body.allow_guest_control),
      participant_count: 1,
      track_id: cleanTrackId,
      title: cleanTitle,
      artist: cleanArtist,
      album: cleanAlbum,
      thumbnail_url: cleanThumb || null,
      is_playing: Boolean(body.is_playing),
      position_ms: cleanPosMs,
      queue: [],
    });
  }

  if (action === "social_jam_join" || action === "social_jam_state") {
    const roomCode = typeof body.room_code === "string"
      ? body.room_code.trim().toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6)
      : "";
    if (roomCode.length !== 6) return jsonResp({ error: "6-character Jam room code required" }, 400);
    const { data: room, error: roomErr } = await admin.from("ferric_jam_rooms").select("*").eq("room_code", roomCode).maybeSingle();
    if (roomErr) return jsonResp({ error: "Could not load Jam room" }, 502);
    if (!room) return jsonResp({ error: "Jam room not found" }, 404);
    const roomUpdatedMs = room.updated_at ? new Date(String(room.updated_at)).getTime() : 0;
    if (roomUpdatedMs > 0 && Date.now() - roomUpdatedMs > 6 * 3600_000) {
      return jsonResp({ error: "Jam room has expired" }, 404);
    }
    if (room.host_account !== ownerAccount && (await isBlockedBetween(admin, ownerAccount, String(room.host_account ?? "")))) {
      return jsonResp({ error: "Jam room not found" }, 404);
    }
    await ensureSocialProfile(admin, ownerAccount);
    if (action === "social_jam_join") {
      const { error: joinErr } = await admin.from("ferric_jam_members").upsert({
        room_code: roomCode,
        member_account: ownerAccount,
        last_seen_at: new Date().toISOString(),
      });
      if (joinErr) return jsonResp({ error: "Could not join Jam room" }, 502);
    } else {
      const { data: existingMem, error: memErr } = await admin
        .from("ferric_jam_members")
        .select("room_code")
        .eq("room_code", roomCode)
        .eq("member_account", ownerAccount)
        .maybeSingle();
      if (memErr) return jsonResp({ error: "Could not verify Jam membership" }, 502);
      if (!existingMem) {
        return jsonResp({ error: "Not a member of this Jam room" }, 403);
      }
      const { error: seenErr } = await admin
        .from("ferric_jam_members")
        .update({ last_seen_at: new Date().toISOString() })
        .eq("room_code", roomCode)
        .eq("member_account", ownerAccount);
      if (seenErr) return jsonResp({ error: "Could not refresh Jam state" }, 502);
    }
    const [
      { data: hostProf, error: hostProfErr },
      { count: members, error: membersErr },
    ] = await Promise.all([
      admin.from("ferric_profiles").select("handle, display_name").eq("owner_account", room.host_account).maybeSingle(),
      admin
        .from("ferric_jam_members")
        .select("*", { count: "exact", head: true })
        .eq("room_code", roomCode)
        .gte("last_seen_at", new Date(Date.now() - 5 * 60_000).toISOString()),
    ]);
    if (hostProfErr || membersErr) return jsonResp({ error: "Could not load Jam room metadata" }, 502);
    const basePos = clampIntMs(room.position_ms);
    const updatedMs = room.position_updated_at ? new Date(String(room.position_updated_at)).getTime() : Date.now();
    const elapsed = room.is_playing ? Math.max(0, Date.now() - updatedMs) : 0;
    return jsonResp({
      room_code: roomCode,
      room_name: String(room.room_name ?? "Ferric Jam"),
      host_handle: String(hostProf?.handle ?? ""),
      host_display_name: String(hostProf?.display_name ?? ""),
      is_host: room.host_account === ownerAccount,
      allow_guest_control: Boolean(room.allow_guest_control),
      participant_count: Math.max(1, Number(members ?? 1)),
      track_id: String(room.track_id ?? ""),
      title: String(room.title ?? ""),
      artist: String(room.artist ?? ""),
      album: String(room.album ?? ""),
      thumbnail_url: room.thumbnail_url ? String(room.thumbnail_url) : null,
      is_playing: Boolean(room.is_playing),
      position_ms: clampIntMs(basePos + elapsed),
      queue: Array.isArray(room.queue_json) ? room.queue_json : [],
    });
  }

  if (action === "social_jam_sync") {
    const roomCode = typeof body.room_code === "string"
      ? body.room_code.trim().toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6)
      : "";
    if (roomCode.length !== 6) return jsonResp({ error: "6-character Jam room code required" }, 400);
    const [{ data: room, error: roomErr }, { data: membership, error: memErr }] = await Promise.all([
      admin.from("ferric_jam_rooms").select("host_account, allow_guest_control, updated_at").eq("room_code", roomCode).maybeSingle(),
      admin.from("ferric_jam_members").select("room_code").eq("room_code", roomCode).eq("member_account", ownerAccount).maybeSingle(),
    ]);
    if (roomErr || memErr) return jsonResp({ error: "Could not verify Jam room state" }, 502);
    if (!room) return jsonResp({ error: "Jam room not found" }, 404);
    const roomUpdatedMs = room.updated_at ? new Date(String(room.updated_at)).getTime() : 0;
    if (roomUpdatedMs > 0 && Date.now() - roomUpdatedMs > 6 * 3600_000) {
      return jsonResp({ error: "Jam room has expired" }, 404);
    }
    if (room.host_account !== ownerAccount) {
      if (!membership || !room.allow_guest_control || (await isBlockedBetween(admin, ownerAccount, String(room.host_account ?? "")))) {
        return jsonResp({ error: "Only the Jam host can change playback right now" }, 403);
      }
    }
    const patch: Record<string, unknown> = {
      track_id: typeof body.track_id === "string" ? body.track_id.trim().slice(0, 256) : "",
      title: typeof body.title === "string" ? body.title.trim().slice(0, 256) : "",
      artist: typeof body.artist === "string" ? body.artist.trim().slice(0, 256) : "",
      album: typeof body.album === "string" ? body.album.trim().slice(0, 256) : "",
      thumbnail_url: sanitizeHttpsUrl(body.thumbnail_url),
      is_playing: Boolean(body.is_playing),
      position_ms: clampIntMs(body.position_ms),
      position_updated_at: new Date().toISOString(),
      updated_at: new Date().toISOString(),
    };
    if (room.host_account === ownerAccount && typeof body.allow_guest_control === "boolean") {
      patch.allow_guest_control = body.allow_guest_control;
    }
    const { error: syncErr } = await admin.from("ferric_jam_rooms").update(patch).eq("room_code", roomCode);
    if (syncErr) return jsonResp({ error: "Jam sync failed" }, 502);
    return jsonResp({ ok: true });
  }

  if (action === "social_jam_queue_add") {
    const prof = await ensureSocialProfile(admin, ownerAccount);
    const roomCode = typeof body.room_code === "string"
      ? body.room_code.trim().toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6)
      : "";
    if (roomCode.length !== 6) return jsonResp({ error: "6-character Jam room code required" }, 400);
    const trackId = typeof body.track_id === "string" ? body.track_id.trim().slice(0, 256) : "";
    const title = typeof body.title === "string" ? body.title.trim().slice(0, 256) : "";
    const artist = typeof body.artist === "string" ? body.artist.trim().slice(0, 256) : "";
    if (!trackId || !title) return jsonResp({ error: "track_id and title required" }, 400);
    const [{ data: room, error: roomErr }, { data: membership, error: memErr }] = await Promise.all([
      admin.from("ferric_jam_rooms").select("host_account, allow_guest_control, queue_json, updated_at").eq("room_code", roomCode).maybeSingle(),
      admin.from("ferric_jam_members").select("room_code").eq("room_code", roomCode).eq("member_account", ownerAccount).maybeSingle(),
    ]);
    if (roomErr || memErr) return jsonResp({ error: "Could not verify Jam room state" }, 502);
    if (!room) return jsonResp({ error: "Jam room not found" }, 404);
    const roomUpdatedMs = room.updated_at ? new Date(String(room.updated_at)).getTime() : 0;
    if (roomUpdatedMs > 0 && Date.now() - roomUpdatedMs > 6 * 3600_000) {
      return jsonResp({ error: "Jam room has expired" }, 404);
    }
    if (room.host_account !== ownerAccount) {
      if (!membership || !room.allow_guest_control || (await isBlockedBetween(admin, ownerAccount, String(room.host_account ?? "")))) {
        return jsonResp({ error: "Join the Jam room (with Guest Control enabled) to add songs" }, 403);
      }
    }
    const queueEntry = {
      track_id: trackId,
      title,
      artist,
      album: typeof body.album === "string" ? body.album.trim().slice(0, 256) : "",
      duration_ms: clampIntMs(body.duration_ms),
      thumbnail_url: sanitizeHttpsUrl(body.thumbnail_url) || null,
      picked_by: `@${String(prof.handle ?? "guest")}`,
    };
    const { data: rpcLen, error: rpcErr } = await admin.rpc("ferric_jam_queue_mutate", {
      p_room_code: roomCode,
      p_op: "add",
      p_item: queueEntry,
      p_remove_index: -1,
    });
    if (!rpcErr) {
      if (rpcLen === -1) return jsonResp({ error: "Jam room not found" }, 404);
      if (rpcLen === -2) return jsonResp({ error: "Invalid Jam queue entry" }, 400);
      if (typeof rpcLen !== "number" || rpcLen < 0) return jsonResp({ error: "Could not update Jam queue" }, 502);
      return jsonResp({ ok: true, queue_len: rpcLen });
    }
    if (!isMissingRpcError(rpcErr)) {
      return jsonResp({ error: "Could not update Jam queue" }, 502);
    }
    const existingQ = Array.isArray(room.queue_json) ? [...room.queue_json] : [];
    existingQ.push(queueEntry);
    const trimmed = existingQ.slice(-40);
    const { error: qErr } = await admin
      .from("ferric_jam_rooms")
      .update({ queue_json: trimmed, updated_at: new Date().toISOString() })
      .eq("room_code", roomCode);
    if (qErr) return jsonResp({ error: "Could not update Jam queue" }, 502);
    return jsonResp({ ok: true, queue_len: trimmed.length });
  }

  if (action === "social_jam_queue_remove") {
    await ensureSocialProfile(admin, ownerAccount);
    const roomCode = typeof body.room_code === "string"
      ? body.room_code.trim().toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6)
      : "";
    const idx = typeof body.index === "number" ? body.index : -1;
    if (roomCode.length !== 6 || !Number.isSafeInteger(idx) || idx < 0 || idx > 2_147_483_647) {
      return jsonResp({ error: "Valid room_code and queue index required" }, 400);
    }
    const [{ data: room, error: roomErr }, { data: membership, error: memErr }] = await Promise.all([
      admin.from("ferric_jam_rooms").select("host_account, allow_guest_control, queue_json, updated_at").eq("room_code", roomCode).maybeSingle(),
      admin.from("ferric_jam_members").select("room_code").eq("room_code", roomCode).eq("member_account", ownerAccount).maybeSingle(),
    ]);
    if (roomErr || memErr) return jsonResp({ error: "Could not verify Jam room state" }, 502);
    if (!room) return jsonResp({ error: "Jam room not found" }, 404);
    const roomUpdatedMs = Date.parse(String(room.updated_at ?? ""));
    if (Number.isFinite(roomUpdatedMs) && Date.now() - roomUpdatedMs > 6 * 3600_000) {
      return jsonResp({ error: "Jam room has expired" }, 404);
    }
    if (room.host_account !== ownerAccount) {
      if (!membership || !room.allow_guest_control) {
        return jsonResp({ error: "Only the Jam host (or guests when enabled) can edit the queue" }, 403);
      }
      if (await isBlockedBetween(admin, ownerAccount, String(room.host_account ?? ""))) {
        return jsonResp({ error: "Not authorized to edit this Jam room" }, 403);
      }
    }
    const { data: rpcLen, error: rpcErr } = await admin.rpc("ferric_jam_queue_mutate", {
      p_room_code: roomCode,
      p_op: "remove",
      p_item: null,
      p_remove_index: idx,
    });
    if (!rpcErr) {
      if (rpcLen === -1) return jsonResp({ error: "Jam room not found" }, 404);
      if (rpcLen === -2) return jsonResp({ error: "Queue index out of range" }, 400);
      if (typeof rpcLen !== "number" || rpcLen < 0) return jsonResp({ error: "Could not remove track from Jam queue" }, 502);
      return jsonResp({ ok: true, queue_len: rpcLen });
    }
    if (!isMissingRpcError(rpcErr)) {
      return jsonResp({ error: "Could not remove track from Jam queue" }, 502);
    }
    const existingQ = Array.isArray(room.queue_json) ? [...room.queue_json] : [];
    if (idx >= existingQ.length) {
      return jsonResp({ error: "Queue index out of range" }, 400);
    }
    existingQ.splice(idx, 1);
    const { error: qErr } = await admin
      .from("ferric_jam_rooms")
      .update({ queue_json: existingQ, updated_at: new Date().toISOString() })
      .eq("room_code", roomCode);
    if (qErr) return jsonResp({ error: "Could not remove track from Jam queue" }, 502);
    return jsonResp({ ok: true, queue_len: existingQ.length });
  }

  if (action === "social_jam_leave") {
    const roomCode = typeof body.room_code === "string"
      ? body.room_code.trim().toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6)
      : "";
    if (roomCode.length !== 6) return jsonResp({ error: "6-character Jam room code required" }, 400);
    const [{ data: room, error: roomErr }, { data: membership, error: memErr }] = await Promise.all([
      admin.from("ferric_jam_rooms").select("host_account").eq("room_code", roomCode).maybeSingle(),
      admin
        .from("ferric_jam_members")
        .select("room_code")
        .eq("room_code", roomCode)
        .eq("member_account", ownerAccount)
        .maybeSingle(),
    ]);
    if (roomErr || memErr) return jsonResp({ error: "Could not verify Jam room membership" }, 502);
    if (!room) return jsonResp({ ok: true });
    if (room.host_account !== ownerAccount && !membership) {
      return jsonResp({ error: "Not a member of this Jam room" }, 403);
    }
    const { error: delErr } = await admin
      .from("ferric_jam_members")
      .delete()
      .eq("room_code", roomCode)
      .eq("member_account", ownerAccount);
    if (delErr) return jsonResp({ error: "Could not leave Jam room" }, 502);
    const { count: remMembers, error: remErr } = await admin
      .from("ferric_jam_members")
      .select("*", { count: "exact", head: true })
      .eq("room_code", roomCode);
    if (remErr || remMembers === null) {
      return jsonResp({ error: "Could not check remaining Jam members" }, 502);
    }
    if (room.host_account === ownerAccount || remMembers === 0) {
      await admin.from("ferric_jam_rooms").delete().eq("room_code", roomCode);
    }
    return jsonResp({ ok: true });
  }

  return jsonResp({ error: "Unknown action" }, 400);
 } catch (err) {
  if (err instanceof DbReadError) {
    return jsonResp({ error: err.message || "Database read failed" }, 503);
  }
  return jsonResp({ error: "Internal server error" }, 500);
 }
});
