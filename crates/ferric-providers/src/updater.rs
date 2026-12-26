use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::{BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

pub const GITHUB_REPO: &str = "Raflyf/Ferric";
const MAX_RELEASE_JSON_BYTES: usize = 512 * 1024;
const MAX_CHECKSUMS_BYTES: usize = 32 * 1024;
const MAX_INSTALLER_BYTES: u64 = 256 * 1024 * 1024;
const CHECK_TIMEOUT: Duration = Duration::from_secs(15);
const DOWNLOAD_TIMEOUT: Duration = Duration::from_secs(600);
const PHASE_TIMEOUT: Duration = Duration::from_secs(20);

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReleaseInfo {
    pub tag: String,
    pub version: String,
    pub release_url: String,
    pub summary: String,
}

#[derive(Clone, Debug)]
pub enum DownloadEvent {
    Progress(Option<u8>),
    Verifying,
    Ready { path: PathBuf, sha256: [u8; 32] },
    Failed(String),
}

pub fn normalize_tag(tag: &str) -> Result<String, String> {
    let parsed = tag
        .strip_prefix('v')
        .and_then(parse_version)
        .ok_or_else(|| "Release tag must be canonical vX.Y.Z".to_string())?;
    Ok(format!("v{}.{}.{}", parsed.0, parsed.1, parsed.2))
}

/// Validate and normalize an Android update tag (`vX.Y.Z` unified or legacy `android-vX.Y.Z`),
/// returning `(canonical_tag, version)`.
pub fn normalize_android_tag(tag: &str) -> Result<(String, String), String> {
    let trimmed = tag.trim();
    if let Some(rest) = trimmed.strip_prefix("android-v") {
        let parsed = parse_version(rest)
            .ok_or_else(|| "Android release tag must be vX.Y.Z or android-vX.Y.Z".to_string())?;
        let ver = format!("{}.{}.{}", parsed.0, parsed.1, parsed.2);
        return Ok((format!("android-v{ver}"), ver));
    }
    if let Some(rest) = trimmed.strip_prefix('v') {
        let parsed = parse_version(rest)
            .ok_or_else(|| "Android release tag must be vX.Y.Z or android-vX.Y.Z".to_string())?;
        let ver = format!("{}.{}.{}", parsed.0, parsed.1, parsed.2);
        return Ok((format!("v{ver}"), ver));
    }
    Err("Android release tag must be vX.Y.Z or android-vX.Y.Z".to_string())
}

pub fn parse_version(text: &str) -> Option<(u32, u32, u32)> {
    let mut parts = text.split('.');
    let mut next_num = || {
        let part = parts.next()?;
        if part.is_empty()
            || !part.bytes().all(|c| c.is_ascii_digit())
            || (part.len() > 1 && part.starts_with('0'))
        {
            return None;
        }
        part.parse::<u32>().ok()
    };
    let value = (next_num()?, next_num()?, next_num()?);
    if parts.next().is_some() {
        None
    } else {
        Some(value)
    }
}

pub fn release_page_url(tag: Option<&str>) -> String {
    match tag.and_then(|t| normalize_tag(t).ok()) {
        Some(canonical) => format!("https://github.com/{GITHUB_REPO}/releases/tag/{canonical}"),
        None => format!("https://github.com/{GITHUB_REPO}/releases"),
    }
}

pub fn installer_filename(tag: &str) -> Result<String, String> {
    let canonical = normalize_tag(tag)?;
    Ok(format!("ferricsetup-{canonical}.msi"))
}

pub fn allowed_download_host(host: &str) -> bool {
    host.eq_ignore_ascii_case("github.com")
        || host.eq_ignore_ascii_case("objects.githubusercontent.com")
        || host.eq_ignore_ascii_case("release-assets.githubusercontent.com")
}

pub fn validate_https_download_url(url: &str) -> Result<(&str, &str), String> {
    if url.bytes().any(|b| b.is_ascii_control()) {
        return Err("Invalid control characters in download URL".to_string());
    }
    let rest = url
        .strip_prefix("https://")
        .ok_or_else(|| "Untrusted update download scheme".to_string())?;
    let (authority, path) = match rest.find('/') {
        Some(idx) => (&rest[..idx], &rest[idx..]),
        None => (rest, "/"),
    };
    if authority.is_empty()
        || authority.contains('@')
        || authority.contains(':')
        || authority.contains(['\\', ' '])
        || !allowed_download_host(authority)
    {
        return Err("Untrusted update download host".to_string());
    }
    if authority.eq_ignore_ascii_case("github.com") {
        let expected_prefix = format!("/{GITHUB_REPO}/");
        if !ferric_core::text::starts_with_ascii_icase(path, &expected_prefix)
            || path.contains("..")
            || path.contains('\\')
            || ferric_core::text::contains_ascii_icase(path, "%2e")
            || ferric_core::text::contains_ascii_icase(path, "%2f")
            || ferric_core::text::contains_ascii_icase(path, "%5c")
        {
            return Err("Untrusted GitHub repository path".to_string());
        }
    }
    Ok((authority, path))
}

pub fn parse_sha256_hex(hex: &str) -> Result<[u8; 32], String> {
    let hex = hex.trim();
    if hex.len() != 64 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err("Invalid SHA256SUMS digest entry".to_string());
    }
    let mut digest = [0u8; 32];
    for (i, slot) in digest.iter_mut().enumerate() {
        *slot = u8::from_str_radix(&hex[i * 2..i * 2 + 2], 16)
            .map_err(|_| "Invalid SHA256SUMS digest entry".to_string())?;
    }
    Ok(digest)
}

pub fn parse_sha256sums(text: &str, expected_file: &str) -> Result<[u8; 32], String> {
    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        let Some((hex_part, file_part)) = line
            .split_once("  ")
            .or_else(|| line.split_once(" *"))
            .or_else(|| line.split_once('\t'))
        else {
            continue;
        };
        if file_part.trim() != expected_file {
            continue;
        }
        return parse_sha256_hex(hex_part);
    }
    Err(format!("Missing checksum entry for {expected_file}"))
}

pub fn resolve_installer_from_sums(
    sums_text: &str,
    tag: &str,
) -> Result<(String, [u8; 32]), String> {
    let canonical = normalize_tag(tag)?;
    let msi_name = format!("ferricsetup-{canonical}.msi");
    let digest = parse_sha256sums(sums_text, &msi_name)?;
    Ok((msi_name, digest))
}

/// Resolve the best matching verified Android `.apk` filename and SHA-256 digest from `SHA256SUMS.txt`.
pub fn resolve_android_apk_from_sums(
    sums_text: &str,
    tag: &str,
    preferred_abis: &[String],
) -> Result<(String, [u8; 32]), String> {
    let (canonical, version) = normalize_android_tag(tag)?;
    let prefers_arm64 = preferred_abis
        .first()
        .is_some_and(|abi| abi.trim().eq_ignore_ascii_case("arm64-v8a"));

    let mut candidates = Vec::with_capacity(4);
    if prefers_arm64 {
        candidates.push(format!("ferric-v{version}-android-arm64-v8a.apk"));
        candidates.push(format!("ferric-android-v{version}-arm64-v8a.apk"));
    }
    candidates.push(format!("ferric-v{version}-android-universal.apk"));
    candidates.push(format!("ferric-android-v{version}-universal.apk"));

    for candidate in candidates {
        if let Ok(digest) = parse_sha256sums(sums_text, &candidate) {
            return Ok((candidate, digest));
        }
    }
    Err(format!(
        "Missing Android APK checksum entry for {canonical}"
    ))
}

pub fn sha256_reader(reader: &mut impl Read) -> Result<[u8; 32], String> {
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 32 * 1024];
    loop {
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("Could not hash downloaded file: {e}"))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    let digest = hasher.finalize();
    let mut out = [0u8; 32];
    out.copy_from_slice(&digest);
    Ok(out)
}

pub fn sha256_file(path: &Path) -> Result<[u8; 32], String> {
    let mut file = File::open(path).map_err(|e| format!("Could not read downloaded file: {e}"))?;
    sha256_reader(&mut file)
}

/// Strictly parse GitHub `/releases/latest` JSON against `current_version`.
/// Rejects drafts, prereleases, non-canonical tags, and malformed types.
pub fn parse_latest_release(
    json_text: &str,
    current_version: &str,
) -> Result<Option<ReleaseInfo>, String> {
    let val: serde_json::Value =
        serde_json::from_str(json_text).map_err(|e| format!("Invalid release JSON: {e}"))?;
    let obj = val
        .as_object()
        .ok_or_else(|| "Release payload is not a JSON object".to_string())?;
    let draft = obj
        .get("draft")
        .and_then(serde_json::Value::as_bool)
        .ok_or_else(|| "Release draft field is missing or invalid".to_string())?;
    let prerelease = obj
        .get("prerelease")
        .and_then(serde_json::Value::as_bool)
        .ok_or_else(|| "Release prerelease field is missing or invalid".to_string())?;
    let tag_raw = obj
        .get("tag_name")
        .and_then(serde_json::Value::as_str)
        .ok_or_else(|| "Release tag is missing or invalid".to_string())?;
    if draft || prerelease {
        return Ok(None);
    }
    let remote = tag_raw
        .strip_prefix('v')
        .and_then(parse_version)
        .ok_or_else(|| "Release tag must be canonical vX.Y.Z".to_string())?;
    let local = parse_version(current_version)
        .ok_or_else(|| "Application version is not X.Y.Z".to_string())?;
    if remote <= local {
        return Ok(None);
    }

    let version = format!("{}.{}.{}", remote.0, remote.1, remote.2);
    let tag = format!("v{version}");
    let summary = obj
        .get("body")
        .and_then(serde_json::Value::as_str)
        .map(extract_short_summary)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| {
            format!("You are on {current_version}. Read what changed, or update now.")
        });
    Ok(Some(ReleaseInfo {
        release_url: release_page_url(Some(&tag)),
        tag,
        version,
        summary,
    }))
}

/// Strictly parse GitHub `/releases` JSON array for the newest stable Desktop release
/// (`vX.Y.Z` tag, ignoring drafts, prereleases, and `android-v*` tags).
pub fn parse_latest_desktop_release(
    json_text: &str,
    current_version: &str,
) -> Result<Option<ReleaseInfo>, String> {
    let local = parse_version(current_version)
        .ok_or_else(|| "Application version is not X.Y.Z".to_string())?;
    let val: serde_json::Value =
        serde_json::from_str(json_text).map_err(|e| format!("Invalid release JSON: {e}"))?;
    let arr = val
        .as_array()
        .ok_or_else(|| "Releases payload is not a JSON array".to_string())?;

    let mut best: Option<((u32, u32, u32), ReleaseInfo)> = None;
    for entry in arr {
        let Some(obj) = entry.as_object() else {
            continue;
        };
        let draft = obj
            .get("draft")
            .and_then(serde_json::Value::as_bool)
            .unwrap_or(true);
        let prerelease = obj
            .get("prerelease")
            .and_then(serde_json::Value::as_bool)
            .unwrap_or(true);
        if draft || prerelease {
            continue;
        }
        let Some(tag_raw) = obj.get("tag_name").and_then(serde_json::Value::as_str) else {
            continue;
        };
        let Some(rest) = tag_raw.strip_prefix('v') else {
            continue;
        };
        let Some(parsed) = parse_version(rest) else {
            continue;
        };
        if parsed <= local {
            continue;
        }
        let version = format!("{}.{}.{}", parsed.0, parsed.1, parsed.2);
        let tag = format!("v{version}");
        let release_url = release_page_url(Some(&tag));
        let summary = obj
            .get("body")
            .and_then(serde_json::Value::as_str)
            .map(extract_short_summary)
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| {
                format!("You are on {current_version}. Read what changed, or update now.")
            });
        if best.as_ref().is_none_or(|(b, _)| parsed > *b) {
            best = Some((
                parsed,
                ReleaseInfo {
                    tag,
                    version,
                    release_url,
                    summary,
                },
            ));
        }
    }
    Ok(best.map(|(_, info)| info))
}

type SemverTriple = (u32, u32, u32);
type ParsedAndroidRelease = (SemverTriple, ReleaseInfo);

/// Parse a single GitHub release JSON object for an Android update
/// (either an `android-vX.Y.Z` tag or a unified `vX.Y.Z` release carrying at least one `.apk` asset).
/// Returns `Ok(None)` when a valid non-draft/non-prerelease release carries `.apk` assets and is <= `current_version`.
/// Returns `Err(...)` if `/releases/latest` is draft/prerelease/malformed or carries no `.apk` assets so callers
/// can fall back to `/releases?per_page=8`.
fn parse_android_release_object(
    obj: &serde_json::Map<String, serde_json::Value>,
    current_version: &str,
    local: SemverTriple,
) -> Result<Option<ParsedAndroidRelease>, ()> {
    let draft = obj
        .get("draft")
        .and_then(serde_json::Value::as_bool)
        .unwrap_or(true);
    let prerelease = obj
        .get("prerelease")
        .and_then(serde_json::Value::as_bool)
        .unwrap_or(true);
    if draft || prerelease {
        return Err(());
    }
    let tag_raw = obj
        .get("tag_name")
        .and_then(serde_json::Value::as_str)
        .ok_or(())?;
    let has_apk_asset = obj
        .get("assets")
        .and_then(serde_json::Value::as_array)
        .is_some_and(|assets| {
            assets.iter().any(|a| {
                a.get("name")
                    .and_then(serde_json::Value::as_str)
                    .is_some_and(|n| n.ends_with(".apk"))
            })
        });
    let (parsed, is_android_tag) = if let Some(rest) = tag_raw.strip_prefix("android-v") {
        if !has_apk_asset {
            return Err(());
        }
        (parse_version(rest).ok_or(())?, true)
    } else if let Some(rest) = tag_raw.strip_prefix('v') {
        if !has_apk_asset {
            return Err(());
        }
        (parse_version(rest).ok_or(())?, false)
    } else {
        return Err(());
    };
    if parsed <= local {
        return Ok(None);
    }
    let version = format!("{}.{}.{}", parsed.0, parsed.1, parsed.2);
    let tag = if is_android_tag {
        format!("android-v{version}")
    } else {
        format!("v{version}")
    };
    let release_url = format!("https://github.com/{GITHUB_REPO}/releases/tag/{tag}");
    let summary = obj
        .get("body")
        .and_then(serde_json::Value::as_str)
        .map(extract_short_summary)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| {
            format!("You are on {current_version}. Read what changed, or update now.")
        });
    Ok(Some((
        parsed,
        ReleaseInfo {
            tag,
            version,
            release_url,
            summary,
        },
    )))
}

/// Parse GitHub `/releases/latest` single JSON object directly for Android APK updates.
/// Returns `Ok(None)` if `/releases/latest` already carries `.apk` assets for an equal/older version;
/// returns `Err(...)` if `/releases/latest` is Desktop-only (`v*` without `.apk`) or invalid.
pub fn parse_latest_android_release_object(
    json_text: &str,
    current_version: &str,
) -> Result<Option<ReleaseInfo>, String> {
    let local = parse_version(current_version)
        .ok_or_else(|| "Application version is not X.Y.Z".to_string())?;
    let val: serde_json::Value =
        serde_json::from_str(json_text).map_err(|e| format!("Invalid release JSON: {e}"))?;
    let obj = val
        .as_object()
        .ok_or_else(|| "Release payload is not a JSON object".to_string())?;
    parse_android_release_object(obj, current_version, local)
        .map(|opt| opt.map(|(_, info)| info))
        .map_err(|()| "Latest release does not carry an Android APK".to_string())
}

/// Strictly parse GitHub `/releases` JSON array for the newest stable Android release
/// (either an `android-vX.Y.Z` tag or a `vX.Y.Z` release carrying at least one `.apk` asset).
pub fn parse_latest_android_release(
    json_text: &str,
    current_version: &str,
) -> Result<Option<ReleaseInfo>, String> {
    let local = parse_version(current_version)
        .ok_or_else(|| "Application version is not X.Y.Z".to_string())?;
    let val: serde_json::Value =
        serde_json::from_str(json_text).map_err(|e| format!("Invalid release JSON: {e}"))?;
    let arr = val
        .as_array()
        .ok_or_else(|| "Releases payload is not a JSON array".to_string())?;

    let mut best: Option<((u32, u32, u32), ReleaseInfo)> = None;
    for entry in arr {
        let Some(obj) = entry.as_object() else {
            continue;
        };
        if let Ok(Some((parsed, info))) = parse_android_release_object(obj, current_version, local)
            && best.as_ref().is_none_or(|(b, _)| parsed > *b)
        {
            best = Some((parsed, info));
        }
    }
    Ok(best.map(|(_, info)| info))
}

fn extract_short_summary(body: &str) -> String {
    let mut lines = Vec::new();
    for raw in body.lines() {
        let trimmed = raw
            .trim()
            .trim_start_matches('#')
            .trim_start_matches('-')
            .trim_start_matches('*')
            .trim();
        if trimmed.is_empty() || trimmed.starts_with("---") || trimmed.starts_with("http") {
            continue;
        }
        lines.push(trimmed);
        if lines.len() >= 2 {
            break;
        }
    }
    let joined = lines.join(" · ");
    if joined.chars().count() > 140 {
        let cut: String = joined.chars().take(137).collect();
        format!("{cut}...")
    } else {
        joined
    }
}

pub fn format_check_status(
    result: &Result<Option<ReleaseInfo>, String>,
    current_version: &str,
) -> String {
    match result {
        Ok(Some(info)) => format!(
            "Update available: {} (current v{current_version})",
            info.tag
        ),
        Ok(None) => format!("You are using the latest version of Ferric (v{current_version})."),
        Err(err) => ferric_core::errors::humanize_error(err, Some("check for updates")),
    }
}

fn check_cancelled(cancelled: &AtomicBool, deadline: Instant) -> Result<(), String> {
    if cancelled.load(Ordering::Relaxed) {
        return Err("Update operation cancelled".to_string());
    }
    if Instant::now() >= deadline {
        return Err("Update operation timed out".to_string());
    }
    Ok(())
}

fn build_strict_agent(total_timeout: Duration, phase_timeout: Duration) -> ureq::Agent {
    let cfg = ureq::Agent::config_builder()
        .max_redirects(0)
        .max_redirects_will_error(false)
        .http_status_as_error(false)
        .timeout_connect(Some(phase_timeout))
        .timeout_recv_response(Some(phase_timeout))
        .timeout_global(Some(total_timeout))
        .build();
    ureq::Agent::new_with_config(cfg)
}

/// Query GitHub `/releases/latest` for a newer stable Ferric release.
/// Sends only `User-Agent: Ferric/<current_version>` (no user data or library paths).
pub fn check_latest_release(
    current_version: &str,
    cancelled: &AtomicBool,
) -> Result<Option<ReleaseInfo>, String> {
    let deadline = Instant::now() + CHECK_TIMEOUT;
    check_cancelled(cancelled, deadline)?;

    let agent = crate::shared_http_agent();
    let url = format!("https://api.github.com/repos/{GITHUB_REPO}/releases/latest");
    let resp = agent
        .get(&url)
        .header("User-Agent", format!("Ferric/{current_version}"))
        .header("Accept", "application/vnd.github+json")
        .call()
        .map_err(|e| {
            ferric_core::errors::humanize_error(&e.to_string(), Some("check for updates"))
        })?;

    check_cancelled(cancelled, deadline)?;
    let status = resp.status().as_u16();
    if status == 404 {
        return Err("No published stable release was found on GitHub".to_string());
    }
    if status != 200 {
        return Err(format!("GitHub update check returned HTTP {status}"));
    }

    let bytes = resp
        .into_body()
        .into_with_config()
        .limit(MAX_RELEASE_JSON_BYTES as u64)
        .read_to_vec()
        .map_err(|e| format!("Could not read GitHub release response: {e}"))?;

    check_cancelled(cancelled, deadline)?;
    let text = std::str::from_utf8(&bytes).map_err(|_| "Release JSON is not UTF-8".to_string())?;
    if let Ok(parsed) = parse_latest_release(text, current_version) {
        return Ok(parsed);
    }
    // If GitHub `/releases/latest` currently points to an `android-v*` release, inspect
    // `/releases` directly so Desktop update checks still discover the latest `vX.Y.Z` tag.
    let is_android_tagged = serde_json::from_str::<serde_json::Value>(text)
        .ok()
        .and_then(|v| {
            v.get("tag_name")?
                .as_str()
                .map(|s| s.starts_with("android-v"))
        })
        .unwrap_or(false);
    if !is_android_tagged {
        return parse_latest_release(text, current_version);
    }

    check_cancelled(cancelled, deadline)?;
    let list_url = format!("https://api.github.com/repos/{GITHUB_REPO}/releases?per_page=15");
    let list_resp = agent
        .get(&list_url)
        .header("User-Agent", format!("Ferric/{current_version}"))
        .header("Accept", "application/vnd.github+json")
        .call()
        .map_err(|e| {
            ferric_core::errors::humanize_error(&e.to_string(), Some("check for updates"))
        })?;
    let list_status = list_resp.status().as_u16();
    if list_status == 404 {
        return Ok(None);
    }
    if list_status != 200 {
        return Err(format!("GitHub update check returned HTTP {list_status}"));
    }
    let list_bytes = list_resp
        .into_body()
        .into_with_config()
        .limit(MAX_RELEASE_JSON_BYTES as u64)
        .read_to_vec()
        .map_err(|e| format!("Could not read GitHub release response: {e}"))?;
    let list_text =
        std::str::from_utf8(&list_bytes).map_err(|_| "Release JSON is not UTF-8".to_string())?;
    parse_latest_desktop_release(list_text, current_version)
}

/// Query GitHub `/releases/latest` first (unified tags carry `.apk` assets directly), falling back
/// to `/releases?per_page=8` for older desktop-only releases so Android never downloads excess JSON.
pub fn check_latest_android_release(
    current_version: &str,
    cancelled: &AtomicBool,
) -> Result<Option<ReleaseInfo>, String> {
    let deadline = Instant::now() + CHECK_TIMEOUT;
    check_cancelled(cancelled, deadline)?;

    let agent = crate::shared_http_agent();
    let latest_url = format!("https://api.github.com/repos/{GITHUB_REPO}/releases/latest");
    if let Ok(latest_resp) = agent
        .get(&latest_url)
        .header("User-Agent", format!("Ferric-Android/{current_version}"))
        .header("Accept", "application/vnd.github+json")
        .call()
        && latest_resp.status().as_u16() == 200
        && let Ok(latest_bytes) = latest_resp
            .into_body()
            .into_with_config()
            .limit(MAX_RELEASE_JSON_BYTES as u64)
            .read_to_vec()
        && let Ok(latest_text) = std::str::from_utf8(&latest_bytes)
        && let Ok(parsed) = parse_latest_android_release_object(latest_text, current_version)
    {
        return Ok(parsed);
    }

    check_cancelled(cancelled, deadline)?;
    let url = format!("https://api.github.com/repos/{GITHUB_REPO}/releases?per_page=8");
    let resp = agent
        .get(&url)
        .header("User-Agent", format!("Ferric-Android/{current_version}"))
        .header("Accept", "application/vnd.github+json")
        .call()
        .map_err(|e| {
            ferric_core::errors::humanize_error(&e.to_string(), Some("check for updates"))
        })?;

    check_cancelled(cancelled, deadline)?;
    let status = resp.status().as_u16();
    if status == 404 {
        return Ok(None);
    }
    if status != 200 {
        return Err(format!("GitHub update check returned HTTP {status}"));
    }

    let bytes = resp
        .into_body()
        .into_with_config()
        .limit(MAX_RELEASE_JSON_BYTES as u64)
        .read_to_vec()
        .map_err(|e| format!("Could not read GitHub release response: {e}"))?;

    check_cancelled(cancelled, deadline)?;
    let text = std::str::from_utf8(&bytes).map_err(|_| "Release JSON is not UTF-8".to_string())?;
    parse_latest_android_release(text, current_version)
}

fn open_verified_github_response(
    initial_url: &str,
    user_agent: &str,
    cancelled: &AtomicBool,
    deadline: Instant,
) -> Result<(ureq::Body, Option<u64>), String> {
    let mut current_url = initial_url.to_owned();
    let initial_remaining = deadline
        .saturating_duration_since(Instant::now())
        .max(Duration::from_secs(1));
    let agent = build_strict_agent(initial_remaining, initial_remaining.min(PHASE_TIMEOUT));
    for _hop in 0..=4 {
        check_cancelled(cancelled, deadline)?;
        validate_https_download_url(&current_url)?;
        let resp = agent
            .get(&current_url)
            .header("User-Agent", user_agent)
            .call()
            .map_err(|e| {
                ferric_core::errors::humanize_error(&e.to_string(), Some("download update"))
            })?;

        let status = resp.status().as_u16();
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            let location = resp
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| "Invalid update redirect header".to_string())?;
            current_url = location.trim().to_owned();
            continue;
        }
        if status == 404 {
            return Err("Update package was not found on GitHub".to_string());
        }
        if status != 200 {
            return Err(format!("Update download returned HTTP {status}"));
        }
        let content_length = resp
            .headers()
            .get("content-length")
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.trim().parse::<u64>().ok());
        return Ok((resp.into_body(), content_length));
    }
    Err("Too many update download redirects".to_string())
}

struct AssetDownloadSpec<'a> {
    asset_url: &'a str,
    user_agent: &'a str,
    asset_name: &'a str,
    expected_sha: [u8; 32],
    updates_dir: &'a Path,
}

fn download_and_verify_github_asset(
    spec: AssetDownloadSpec<'_>,
    cancelled: &AtomicBool,
    deadline: Instant,
    on_progress: &mut impl FnMut(Option<u8>),
) -> Result<(PathBuf, [u8; 32]), String> {
    let (body, total_bytes) =
        open_verified_github_response(spec.asset_url, spec.user_agent, cancelled, deadline)?;
    if total_bytes.is_some_and(|n| n > MAX_INSTALLER_BYTES) {
        return Err("Update package exceeds maximum allowed size".to_string());
    }

    fs::create_dir_all(spec.updates_dir)
        .map_err(|e| format!("Could not prepare updates folder: {e}"))?;
    let final_path = spec.updates_dir.join(spec.asset_name);
    let nonce = ferric_core::secrets::csprng_hex(8);
    let part_path = spec
        .updates_dir
        .join(format!("{}.{nonce}.part", spec.asset_name));

    let write_res: Result<(), String> = (|| {
        let mut reader = body.into_with_config().limit(MAX_INSTALLER_BYTES).reader();
        let file = fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&part_path)
            .map_err(|e| format!("Could not create download file: {e}"))?;
        let mut writer = BufWriter::new(file);
        let mut downloaded = 0u64;
        let mut last_pct: Option<u8> = None;
        let mut buf = vec![0u8; 32 * 1024];

        loop {
            check_cancelled(cancelled, deadline)?;
            let n = reader
                .read(&mut buf)
                .map_err(|e| format!("Download read failed: {e}"))?;
            if n == 0 {
                break;
            }
            downloaded = downloaded
                .checked_add(n as u64)
                .ok_or_else(|| "Download size overflow".to_string())?;
            if downloaded > MAX_INSTALLER_BYTES {
                return Err("Update download exceeded maximum allowed size".to_string());
            }
            writer
                .write_all(&buf[..n])
                .map_err(|e| format!("Could not write download file: {e}"))?;
            if let Some(total) = total_bytes.filter(|&t| t > 0) {
                let pct = ((downloaded.saturating_mul(100)) / total).min(99) as u8;
                if last_pct != Some(pct) {
                    last_pct = Some(pct);
                    on_progress(Some(pct));
                }
            } else if last_pct.is_none() {
                last_pct = Some(0);
                on_progress(None);
            }
        }
        writer
            .flush()
            .map_err(|e| format!("Could not flush download file: {e}"))?;
        if downloaded == 0 {
            return Err("Downloaded update package was empty".to_string());
        }
        Ok(())
    })();

    if let Err(err) = write_res {
        let _ = fs::remove_file(&part_path);
        return Err(err);
    }

    if let Err(err) = check_cancelled(cancelled, deadline) {
        let _ = fs::remove_file(&part_path);
        return Err(err);
    }
    on_progress(Some(100));
    let actual_sha = match sha256_file(&part_path) {
        Ok(digest) => digest,
        Err(err) => {
            let _ = fs::remove_file(&part_path);
            return Err(err);
        }
    };
    if let Err(err) = check_cancelled(cancelled, deadline) {
        let _ = fs::remove_file(&part_path);
        return Err(err);
    }
    if actual_sha != spec.expected_sha {
        let _ = fs::remove_file(&part_path);
        return Err("Update package SHA-256 verification failed".to_string());
    }

    if final_path.exists() {
        let _ = fs::remove_file(&final_path);
    }
    if let Err(err) = fs::rename(&part_path, &final_path) {
        let _ = fs::remove_file(&part_path);
        return Err(format!("Could not finalize update package: {err}"));
    }
    Ok((final_path, spec.expected_sha))
}

/// Download `SHA256SUMS.txt` and `ferricsetup-{tag}.msi` exclusively from allowlisted GitHub hosts,
/// stream to an exclusively-created CSPRNG `.part` file, verify SHA-256, and atomically rename on success.
pub fn download_verified_installer(
    tag: &str,
    current_version: &str,
    updates_dir: &Path,
    cancelled: &AtomicBool,
    mut on_progress: impl FnMut(Option<u8>),
) -> Result<(PathBuf, [u8; 32]), String> {
    let canonical = normalize_tag(tag)?;
    let user_agent = format!("Ferric/{current_version}");
    let deadline = Instant::now() + DOWNLOAD_TIMEOUT;

    on_progress(Some(0));
    let sums_url =
        format!("https://github.com/{GITHUB_REPO}/releases/download/{canonical}/SHA256SUMS.txt");
    let (sums_body, _) =
        open_verified_github_response(&sums_url, &user_agent, cancelled, deadline)?;
    let sums_bytes = sums_body
        .into_with_config()
        .limit(MAX_CHECKSUMS_BYTES as u64)
        .read_to_vec()
        .map_err(|e| format!("Could not read SHA256SUMS.txt: {e}"))?;
    let sums_text =
        std::str::from_utf8(&sums_bytes).map_err(|_| "SHA256SUMS.txt is not UTF-8".to_string())?;
    let (installer_name, expected_sha) = resolve_installer_from_sums(sums_text, &canonical)?;

    let msi_url =
        format!("https://github.com/{GITHUB_REPO}/releases/download/{canonical}/{installer_name}");
    download_and_verify_github_asset(
        AssetDownloadSpec {
            asset_url: &msi_url,
            user_agent: &user_agent,
            asset_name: &installer_name,
            expected_sha,
            updates_dir,
        },
        cancelled,
        deadline,
        &mut on_progress,
    )
}

/// Download `SHA256SUMS.txt` and the best-matching Android `.apk` (`arm64-v8a` or `universal`)
/// exclusively from allowlisted GitHub hosts, stream to a CSPRNG `.part` file, verify SHA-256,
/// and atomically rename on success.
pub fn download_verified_android_apk(
    tag: &str,
    current_version: &str,
    preferred_abis: &[String],
    updates_dir: &Path,
    cancelled: &AtomicBool,
    mut on_progress: impl FnMut(Option<u8>),
) -> Result<(PathBuf, [u8; 32]), String> {
    let (canonical, _) = normalize_android_tag(tag)?;
    let user_agent = format!("Ferric-Android/{current_version}");
    let deadline = Instant::now() + DOWNLOAD_TIMEOUT;

    on_progress(None);
    let sums_url =
        format!("https://github.com/{GITHUB_REPO}/releases/download/{canonical}/SHA256SUMS.txt");
    let (sums_body, _) =
        open_verified_github_response(&sums_url, &user_agent, cancelled, deadline)?;
    let sums_bytes = sums_body
        .into_with_config()
        .limit(MAX_CHECKSUMS_BYTES as u64)
        .read_to_vec()
        .map_err(|e| format!("Could not read SHA256SUMS.txt: {e}"))?;
    let sums_text =
        std::str::from_utf8(&sums_bytes).map_err(|_| "SHA256SUMS.txt is not UTF-8".to_string())?;
    let (apk_name, expected_sha) =
        resolve_android_apk_from_sums(sums_text, &canonical, preferred_abis)?;

    let final_path = updates_dir.join(&apk_name);
    if final_path.is_file() && sha256_file(&final_path).ok() == Some(expected_sha) {
        on_progress(Some(100));
        return Ok((final_path, expected_sha));
    }

    fs::create_dir_all(updates_dir)
        .map_err(|e| format!("Could not prepare updates folder: {e}"))?;
    if let Ok(entries) = fs::read_dir(updates_dir) {
        let now = std::time::SystemTime::now();
        for entry in entries.flatten() {
            let path = entry.path();
            let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
                continue;
            };
            let is_old_apk = name != apk_name && name.ends_with(".apk");
            let is_stale_part = name.ends_with(".part")
                && path
                    .metadata()
                    .and_then(|m| m.modified())
                    .ok()
                    .and_then(|t| now.duration_since(t).ok())
                    .is_some_and(|age| age > Duration::from_secs(600));
            if is_old_apk || is_stale_part {
                let _ = fs::remove_file(path);
            }
        }
    }

    on_progress(Some(0));
    let apk_url =
        format!("https://github.com/{GITHUB_REPO}/releases/download/{canonical}/{apk_name}");
    download_and_verify_github_asset(
        AssetDownloadSpec {
            asset_url: &apk_url,
            user_agent: &user_agent,
            asset_name: &apk_name,
            expected_sha,
            updates_dir,
        },
        cancelled,
        deadline,
        &mut on_progress,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn versions_are_strict_numeric_triples() {
        assert_eq!(parse_version("0.1.0"), Some((0, 1, 0)));
        assert!(parse_version("0.10.0") > parse_version("0.9.99"));
        for bad in [
            "",
            "1.2",
            "1.2.3.4",
            "v1.2.3",
            "01.2.3",
            "1.2.03",
            "1.2.3-alpha",
            "1.2.3+build",
            "1.-2.3",
            "1. 2.3",
        ] {
            assert_eq!(parse_version(bad), None, "unexpectedly accepted {bad}");
        }
    }

    #[test]
    fn release_parser_filters_drafts_prereleases_and_older_versions() {
        let newer = parse_latest_release(
            r###"{"tag_name":"v0.2.0","draft":false,"prerelease":false,"body":"## Added\n- Better Native Acrylic visuals"}"###,
            "0.1.0",
        )
        .expect("parse newer")
        .expect("should detect update");
        assert_eq!(newer.tag, "v0.2.0");
        assert_eq!(newer.version, "0.2.0");
        assert_eq!(
            newer.release_url,
            "https://github.com/Raflyf/Ferric/releases/tag/v0.2.0"
        );
        assert!(newer.summary.contains("Better Native Acrylic visuals"));

        assert_eq!(
            parse_latest_release(
                r#"{"tag_name":"v0.1.0","draft":false,"prerelease":false}"#,
                "0.1.0"
            )
            .expect("same version"),
            None
        );
        assert_eq!(
            parse_latest_release(
                r#"{"tag_name":"v0.9.0","draft":true,"prerelease":false}"#,
                "0.1.0"
            )
            .expect("draft ignored"),
            None
        );
        assert_eq!(
            parse_latest_release(
                r#"{"tag_name":"v0.9.0-beta","draft":false,"prerelease":true}"#,
                "0.1.0"
            )
            .expect("prerelease ignored"),
            None
        );
        for malformed in [
            "not json",
            "{}",
            r#"{"tag_name":"v01.2.0","draft":false,"prerelease":false}"#,
            r#"{"tag_name":"v0.2.0-rc1","draft":false,"prerelease":false}"#,
        ] {
            assert!(
                parse_latest_release(malformed, "0.1.0").is_err(),
                "accepted malformed: {malformed}"
            );
        }
    }

    #[test]
    fn checksum_and_url_validation_enforce_github_hosts_and_exact_sha256() {
        assert_eq!(
            installer_filename("v0.2.0").expect("msi name"),
            "ferricsetup-v0.2.0.msi"
        );
        assert!(installer_filename("../evil").is_err());

        assert!(
            validate_https_download_url(
                "https://github.com/Raflyf/Ferric/releases/download/v0.2.0/ferricsetup-v0.2.0.msi"
            )
            .is_ok()
        );
        assert!(
            validate_https_download_url(
                "https://objects.githubusercontent.com/github-production/ferric"
            )
            .is_ok()
        );
        assert!(
            validate_https_download_url(
                "https://release-assets.githubusercontent.com/github-production/ferric"
            )
            .is_ok()
        );
        assert!(validate_https_download_url("http://github.com/a").is_err());
        assert!(validate_https_download_url("https://evil.example/a.msi").is_err());
        assert!(validate_https_download_url("https://github.com@evil.example/a.msi").is_err());

        let expected = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        let manifest = format!("{expected}  ferricsetup-v0.2.0.msi\n");
        let (name, sha) = resolve_installer_from_sums(&manifest, "v0.2.0").expect("resolve msi");
        assert_eq!(name, "ferricsetup-v0.2.0.msi");
        assert_eq!(sha[0], 0x01);
        assert_eq!(sha[31], 0xef);
        assert!(parse_sha256sums(&manifest, "other.msi").is_err());

        let tmp =
            std::env::temp_dir().join(format!("ferric-sha256-test-{}.bin", std::process::id()));
        fs::write(&tmp, b"abc").expect("write temp");
        let digest = sha256_file(&tmp).expect("hash file");
        let _ = fs::remove_file(&tmp);
        assert_eq!(
            digest,
            [
                0xba, 0x78, 0x16, 0xbf, 0x8f, 0x01, 0xcf, 0xea, 0x41, 0x41, 0x40, 0xde, 0x5d, 0xae,
                0x22, 0x23, 0xb0, 0x03, 0x61, 0xa3, 0x96, 0x17, 0x7a, 0x9c, 0xb4, 0x10, 0xff, 0x61,
                0xf2, 0x00, 0x15, 0xad
            ]
        );
    }

    #[test]
    fn cancelled_check_skips_network() {
        let err = check_latest_release("0.1.0", &AtomicBool::new(true)).unwrap_err();
        assert!(err.contains("cancelled"));
    }

    #[test]
    fn android_release_parser_ignores_desktop_only_releases() {
        let desktop_only = r#"[
            {
                "draft": false,
                "prerelease": false,
                "tag_name": "v0.1.3",
                "body": "Desktop release",
                "assets": [
                    { "name": "ferricsetup-v0.1.3.msi" },
                    { "name": "Ferric-v0.1.3-windows-x86_64.zip" }
                ]
            }
        ]"#;
        assert!(
            parse_latest_android_release(desktop_only, "0.1.0")
                .expect("parse desktop-only json")
                .is_none()
        );

        let mixed = r#"[
            {
                "draft": false,
                "prerelease": false,
                "tag_name": "v0.1.3",
                "body": "Desktop only",
                "assets": [{ "name": "ferricsetup-v0.1.3.msi" }]
            },
            {
                "draft": false,
                "prerelease": false,
                "tag_name": "android-v0.1.1",
                "body": "Android update",
                "assets": [{ "name": "ferric-v0.1.1-android-arm64-v8a.apk" }]
            }
        ]"#;
        let found = parse_latest_android_release(mixed, "0.1.0")
            .expect("parse android release")
            .expect("android release found");
        assert_eq!(found.tag, "android-v0.1.1");
        assert_eq!(found.version, "0.1.1");
    }

    #[test]
    fn desktop_releases_array_skips_android_tags() {
        let mixed = r#"[
            {
                "draft": false,
                "prerelease": false,
                "tag_name": "android-v0.9.0",
                "body": "Android release"
            },
            {
                "draft": false,
                "prerelease": false,
                "tag_name": "v0.1.4",
                "body": "Desktop update"
            }
        ]"#;
        let found = parse_latest_desktop_release(mixed, "0.1.3")
            .expect("parse desktop releases")
            .expect("desktop release found");
        assert_eq!(found.tag, "v0.1.4");
        assert_eq!(found.version, "0.1.4");
    }

    #[test]
    fn unified_v014_release_parsed_by_both_desktop_and_android_updaters() {
        let unified_obj = r###"{
            "draft": false,
            "prerelease": false,
            "tag_name": "v0.1.4",
            "body": "## Ferric v0.1.4\n\nUnified Windows Desktop & Android production release with playback, Connect, and UI fixes.",
            "assets": [
                { "name": "ferricsetup-v0.1.4.msi" },
                { "name": "Ferric-v0.1.4-windows-x86_64.zip" },
                { "name": "ferric-v0.1.4-android-arm64-v8a.apk" },
                { "name": "ferric-v0.1.4-android-universal.apk" },
                { "name": "SHA256SUMS.txt" }
            ]
        }"###;
        let desk = parse_latest_release(unified_obj, "0.1.3")
            .expect("desktop parse unified")
            .expect("desktop update available");
        assert_eq!(desk.tag, "v0.1.4");
        assert_eq!(desk.version, "0.1.4");
        assert!(desk.summary.contains("Unified Windows Desktop"));

        let and_obj = parse_latest_android_release_object(unified_obj, "0.1.3")
            .expect("android latest parse unified")
            .expect("android update available");
        assert_eq!(and_obj.tag, "v0.1.4");
        assert_eq!(and_obj.version, "0.1.4");
        assert_eq!(
            parse_latest_android_release_object(unified_obj, "0.1.4")
                .expect("android same version"),
            None
        );

        let wrapped = format!("[{unified_obj}]");
        let and_arr = parse_latest_android_release(&wrapped, "0.1.3")
            .expect("android array parse unified")
            .expect("android update found");
        assert_eq!(and_arr.tag, "v0.1.4");

        let sums = "1111111111111111111111111111111111111111111111111111111111111111  ferricsetup-v0.1.4.msi\n\
                    2222222222222222222222222222222222222222222222222222222222222222  ferric-v0.1.4-android-arm64-v8a.apk\n";
        let (msi_name, _) =
            resolve_installer_from_sums(sums, "v0.1.4").expect("resolve unified msi");
        assert_eq!(msi_name, "ferricsetup-v0.1.4.msi");
    }

    #[test]
    fn normalize_android_tag_accepts_unified_and_legacy_tags() {
        assert_eq!(
            normalize_android_tag("v0.1.4"),
            Ok(("v0.1.4".to_string(), "0.1.4".to_string()))
        );
        assert_eq!(
            normalize_android_tag("android-v0.1.3"),
            Ok(("android-v0.1.3".to_string(), "0.1.3".to_string()))
        );
        assert!(normalize_android_tag("v0.1.4-beta").is_err());
        assert!(normalize_android_tag("android-v01.2.3").is_err());
        assert!(normalize_android_tag("../evil").is_err());
    }

    #[test]
    fn resolve_android_apk_prefers_arm64_and_falls_back_to_universal() {
        let unified_sums = "\
2222222222222222222222222222222222222222222222222222222222222222  ferric-v0.1.4-android-arm64-v8a.apk\n\
3333333333333333333333333333333333333333333333333333333333333333  ferric-v0.1.4-android-universal.apk\n";

        let (arm64_name, _) = resolve_android_apk_from_sums(
            unified_sums,
            "v0.1.4",
            &["arm64-v8a".to_string(), "armeabi-v7a".to_string()],
        )
        .expect("arm64 match");
        assert_eq!(arm64_name, "ferric-v0.1.4-android-arm64-v8a.apk");

        let (univ_name, _) =
            resolve_android_apk_from_sums(unified_sums, "v0.1.4", &["armeabi-v7a".to_string()])
                .expect("universal match");
        assert_eq!(univ_name, "ferric-v0.1.4-android-universal.apk");

        let legacy_sums = "4444444444444444444444444444444444444444444444444444444444444444  ferric-android-v0.1.3-arm64-v8a.apk\n";
        let (legacy_arm64, _) = resolve_android_apk_from_sums(
            legacy_sums,
            "android-v0.1.3",
            &["arm64-v8a".to_string()],
        )
        .expect("legacy arm64 match");
        assert_eq!(legacy_arm64, "ferric-android-v0.1.3-arm64-v8a.apk");
    }
}
