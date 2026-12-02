use std::borrow::Cow;

/// Strip low-level transport/DNS/OS error noise and produce clear, human-readable messages
/// for user-facing toasts, banners, dialogs, and status labels on Windows Desktop & Android.
#[must_use]
pub fn humanize_error(raw: &str, context: Option<&str>) -> String {
    let stripped = strip_known_prefixes(raw.trim());
    let first_line = stripped.lines().next().unwrap_or(stripped).trim();
    if first_line.is_empty() {
        return match context.filter(|c| !c.trim().is_empty()) {
            Some(ctx) => format!("Couldn't {ctx}. Please try again."),
            None => "Something went wrong. Please try again.".to_string(),
        };
    }

    let lower = first_line.to_ascii_lowercase();
    if is_offline_or_dns(&lower) {
        return match context.map(str::trim).filter(|c| !c.is_empty()) {
            Some(ctx) => {
                format!("You're offline. Couldn't {ctx} — check your internet connection.")
            }
            None => {
                "You're offline. Please check your internet connection and try again.".to_string()
            }
        };
    }
    if is_timeout(&lower) {
        return match context.map(str::trim).filter(|c| !c.is_empty()) {
            Some(ctx) => format!("Connection timed out while trying to {ctx}. Try again."),
            None => "Connection timed out. Please check your internet and try again.".to_string(),
        };
    }
    if is_interrupted(&lower) {
        return match context.map(str::trim).filter(|c| !c.is_empty()) {
            Some(ctx) => format!("Connection dropped while trying to {ctx}. Please try again."),
            None => "Connection was interrupted. Please try again.".to_string(),
        };
    }
    if is_rate_limited(&lower) {
        return "Too many requests right now. Wait a moment and try again.".to_string();
    }
    if is_server_unavailable(&lower) {
        return "Music service is temporarily unavailable. Please try again shortly.".to_string();
    }
    if is_auth_expired(&lower) {
        return "Your session expired. Please sign in again.".to_string();
    }
    if is_corrupt_or_unsupported_audio(&lower) {
        return "This audio file isn't supported or looks damaged.".to_string();
    }

    let sanitized = redact_paths_and_queries(first_line);
    let cleaned = sanitize_whitespace_and_urls(&sanitized);
    clip_chars(&cleaned, 140)
}

fn strip_known_prefixes(mut text: &str) -> &str {
    loop {
        let trimmed = text.trim_start();
        let next = [
            "provider error:",
            "network request failed:",
            "network error while checking updates:",
            "io error:",
            "http error:",
            "database error:",
            "download request failed:",
            "download read failed:",
            "stream failed:",
            "artwork fetch failed:",
            "decoder error:",
        ]
        .iter()
        .find_map(|prefix| strip_ascii_icase_prefix(trimmed, prefix));
        match next {
            Some(rest) if !rest.trim().is_empty() => text = rest.trim(),
            _ => return trimmed,
        }
    }
}

fn strip_ascii_icase_prefix<'a>(s: &'a str, prefix: &str) -> Option<&'a str> {
    let head = s.get(..prefix.len())?;
    head.eq_ignore_ascii_case(prefix)
        .then(|| &s[prefix.len()..])
}

fn is_offline_or_dns(lower: &str) -> bool {
    const NEEDLES: &[&str] = &[
        "you're offline",
        "no internet",
        "network is unreachable",
        "network unreachable",
        "no route to host",
        "host is unreachable",
        "failed to lookup address",
        "no such host is known",
        "temporary failure in name resolution",
        "name or service not known",
        "dns",
        "os error 11001",
        "os error 11004",
        "os error 10051",
        "os error 10061",
        "os error 10065",
        "os error 101",
        "os error 111",
        "os error 113",
        "connection refused",
        "failed to connect",
        "io: unknown",
        "unknownhostexception",
        "networkonmainthread",
        "not connected to internet",
        "offline",
        "enetunreach",
        "ehostunreach",
        "econnrefused",
    ];
    NEEDLES.iter().any(|n| lower.contains(n))
}

fn is_timeout(lower: &str) -> bool {
    const NEEDLES: &[&str] = &[
        "timed out",
        "timeout",
        "deadline",
        "os error 10060",
        "os error 110",
        "etimedout",
    ];
    NEEDLES.iter().any(|n| lower.contains(n))
}

fn is_interrupted(lower: &str) -> bool {
    const NEEDLES: &[&str] = &[
        "connection reset",
        "connection aborted",
        "unexpected eof",
        "broken pipe",
        "os error 10053",
        "os error 10054",
        "econnreset",
        "tls handshake",
        "ssl",
        "certificate",
        "stream closed before",
    ];
    NEEDLES.iter().any(|n| lower.contains(n))
}

fn is_rate_limited(lower: &str) -> bool {
    lower.contains("http 429") || lower.contains("429 too many") || lower.contains("rate limit")
}

fn is_server_unavailable(lower: &str) -> bool {
    lower.contains("http 500")
        || lower.contains("http 502")
        || lower.contains("http 503")
        || lower.contains("http 504")
        || lower.contains("502 bad gateway")
        || lower.contains("503 service")
}

fn is_auth_expired(lower: &str) -> bool {
    lower.contains("http 401")
        || lower.contains("unauthorized")
        || lower.contains("session expired")
        || lower.contains("token expired")
}

fn is_corrupt_or_unsupported_audio(lower: &str) -> bool {
    lower.contains("no suitable format reader")
        || lower.contains("unsupported feature")
        || lower.contains("unable to decode")
        || lower.contains("no audio track found")
}

fn redact_paths_and_queries(text: &str) -> Cow<'_, str> {
    if !text.contains(":\\")
        && !text.contains("/Users/")
        && !text.contains("/data/user/")
        && !text.contains('?')
    {
        return Cow::Borrowed(text);
    }
    let out = text
        .split_whitespace()
        .map(|tok| {
            if tok.contains(":\\") || tok.contains("/data/user/") || tok.contains("/Users/") {
                "[local path]".to_string()
            } else if let Some(q_idx) = tok.find('?')
                && (tok.starts_with("http://") || tok.starts_with("https://"))
            {
                tok[..q_idx].to_string()
            } else {
                tok.to_string()
            }
        })
        .collect::<Vec<_>>()
        .join(" ");
    Cow::Owned(out)
}

fn sanitize_whitespace_and_urls(text: &str) -> String {
    text.chars()
        .map(|ch| {
            if ch.is_control() || ch == '\u{FFFD}' {
                ' '
            } else {
                ch
            }
        })
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn clip_chars(text: &str, max_chars: usize) -> String {
    let end_byte = text
        .char_indices()
        .nth(max_chars)
        .map_or(text.len(), |(idx, _)| idx);
    if end_byte < text.len() {
        let mut s = text[..end_byte].trim_end().to_string();
        s.push_str("...");
        s
    } else {
        text.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::humanize_error;

    #[test]
    fn translates_dns_and_offline_errors_humanely() {
        let msg = humanize_error(
            "network request failed: dns failed: No such host is known. (os error 11001)",
            Some("load Home"),
        );
        assert!(msg.contains("You're offline"));
        assert!(msg.contains("load Home"));
        assert!(!msg.contains("11001"));
        assert!(!msg.contains("dns"));

        let linux = humanize_error("Network is unreachable (os error 101)", None);
        assert!(linux.contains("You're offline"));
        assert!(!linux.contains("os error"));
    }

    #[test]
    fn translates_timeout_rate_limit_and_server_errors() {
        assert!(
            humanize_error("operation timed out (os error 10060)", Some("search"))
                .contains("timed out")
        );
        assert!(humanize_error("YouTube Music returned HTTP 429", None).contains("Too many"));
        assert!(humanize_error("HTTP 503 Service Unavailable", None).contains("unavailable"));
    }

    #[test]
    fn redacts_paths_and_preserves_meaningful_app_messages() {
        let redacted = humanize_error("Cannot open C:\\Users\\RaflyF\\music\\a.flac", None);
        assert!(redacted.contains("[local path]"));
        assert!(!redacted.contains("RaflyF"));

        let clean = humanize_error("Local device track file is missing", None);
        assert_eq!(clean, "Local device track file is missing");
    }
}
