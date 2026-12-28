//! Zero-allocation ASCII case-insensitive string matching and comparison utilities.
//!
//! Used across library filters, instant search, playlist/album/artist sorting,
//! AutoEq lookup, and feed parsers so high-frequency UI/search loops avoid
//! temporary `String::to_ascii_lowercase()` heap allocations.

use std::cmp::Ordering;

/// Find the first UTF-8-aligned byte offset of `needle` inside `haystack`
/// using ASCII case-insensitive matching without allocating.
#[inline]
pub fn find_ascii_icase(haystack: &str, needle: &str) -> Option<usize> {
    if needle.is_empty() {
        return Some(0);
    }
    let h = haystack.as_bytes();
    let n = needle.as_bytes();
    if n.len() > h.len() {
        return None;
    }
    let first_low = n[0].to_ascii_lowercase();
    let last_start = h.len() - n.len();
    for i in 0..=last_start {
        if h[i].to_ascii_lowercase() == first_low
            && h[i..i + n.len()].eq_ignore_ascii_case(n)
            && haystack.is_char_boundary(i)
        {
            return Some(i);
        }
    }
    None
}

/// Zero-allocation ASCII case-insensitive substring check.
#[inline]
pub fn contains_ascii_icase(haystack: &str, needle: &str) -> bool {
    find_ascii_icase(haystack, needle).is_some()
}

/// Zero-allocation ASCII case-insensitive prefix check.
#[inline]
pub fn starts_with_ascii_icase(haystack: &str, prefix: &str) -> bool {
    haystack
        .as_bytes()
        .get(..prefix.len())
        .is_some_and(|head| head.eq_ignore_ascii_case(prefix.as_bytes()))
}

/// Zero-allocation ASCII case-insensitive suffix check.
#[inline]
pub fn ends_with_ascii_icase(haystack: &str, suffix: &str) -> bool {
    haystack
        .len()
        .checked_sub(suffix.len())
        .and_then(|start| haystack.as_bytes().get(start..))
        .is_some_and(|tail| tail.eq_ignore_ascii_case(suffix.as_bytes()))
}

/// Zero-allocation ASCII case-insensitive lexicographical comparator.
#[inline]
pub fn cmp_ascii_icase(a: &str, b: &str) -> Ordering {
    for (ba, bb) in a.bytes().zip(b.bytes()) {
        let ord = ba.to_ascii_lowercase().cmp(&bb.to_ascii_lowercase());
        if ord != Ordering::Equal {
            return ord;
        }
    }
    a.len().cmp(&b.len())
}

/// Strip noisy YTM/Spotify trailing metadata badges from an artist string (e.g. `"Bruno Mars · Single"`,
/// `"Payung Teduh - Topic"`).
pub fn clean_artist_display(raw: &str) -> String {
    let mut s = raw.trim();
    if s.is_empty() {
        return String::new();
    }
    for sep in [" · ", " • ", "·", "•"] {
        if let Some(idx) = s.find(sep) {
            let tail = s[idx + sep.len()..].trim();
            if starts_with_ascii_icase(tail, "single")
                || starts_with_ascii_icase(tail, "ep")
                || starts_with_ascii_icase(tail, "album")
                || starts_with_ascii_icase(tail, "song")
                || starts_with_ascii_icase(tail, "video")
                || starts_with_ascii_icase(tail, "topic")
                || contains_ascii_icase(tail, "views")
                || contains_ascii_icase(tail, "plays")
                || contains_ascii_icase(tail, "subscribers")
            {
                s = s[..idx].trim();
            }
        }
    }
    if ends_with_ascii_icase(s, " - topic") && s.len() > 8 {
        s = s[..s.len() - 8].trim();
    }
    s.trim_matches(|c: char| c.is_whitespace() || matches!(c, '·' | '•'))
        .to_string()
}

/// Split a multi-artist credit line (`"Ariana Grande, Nicki Minaj"`, `"Kendrick Lamar & SZA"`,
/// `"24kGoldn feat. iann dior"`) into deduplicated individual artist names, matching Spotify's
/// per-artist grouping while keeping compact names like `"R&B"` intact.
pub fn split_track_artists(raw: &str) -> Vec<String> {
    let cleaned = clean_artist_display(raw);
    if cleaned.is_empty()
        || cleaned.eq_ignore_ascii_case("unknown artist")
        || cleaned.eq_ignore_ascii_case("youtube music")
        || cleaned.eq_ignore_ascii_case("unknown")
    {
        return Vec::new();
    }

    let mut segments = vec![cleaned];
    for delim in [
        ",",
        ";",
        " & ",
        " feat. ",
        " feat ",
        " ft. ",
        " ft ",
        " featuring ",
        " with ",
        " x ",
        " × ",
    ] {
        let mut next = Vec::with_capacity(segments.len());
        for seg in segments {
            let mut rest = seg.as_str();
            while let Some(pos) = find_ascii_icase(rest, delim) {
                let left = rest[..pos].trim();
                if !left.is_empty() {
                    next.push(left.to_string());
                }
                rest = rest[pos + delim.len()..].trim();
            }
            if !rest.is_empty() {
                next.push(rest.to_string());
            }
        }
        segments = next;
    }

    let mut out = Vec::with_capacity(segments.len());
    let mut seen: Vec<String> = Vec::with_capacity(segments.len());
    for seg in segments {
        let item = clean_artist_display(&seg);
        if item.is_empty()
            || item.eq_ignore_ascii_case("unknown artist")
            || item.eq_ignore_ascii_case("various artists")
            || item.eq_ignore_ascii_case("youtube music")
        {
            continue;
        }
        let low = item.to_lowercase();
        if !seen.iter().any(|s| s == &low) {
            seen.push(low);
            out.push(item);
        }
    }
    out
}

/// Return the clean primary (lead) artist display name for a track credit line.
pub fn primary_artist_display(raw: &str) -> String {
    if let Some(first) = split_track_artists(raw).into_iter().next() {
        return first;
    }
    clean_artist_display(raw)
}

fn is_noise_group(inner: &str, mode_album: bool) -> bool {
    let t = inner.trim();
    if t.is_empty() {
        return true;
    }
    if mode_album {
        contains_ascii_icase(t, "deluxe")
            || contains_ascii_icase(t, "expanded")
            || contains_ascii_icase(t, "complete")
            || contains_ascii_icase(t, "special")
            || contains_ascii_icase(t, "anniversary")
            || contains_ascii_icase(t, "bonus")
            || contains_ascii_icase(t, "remaster")
            || contains_ascii_icase(t, "edition")
            || contains_ascii_icase(t, "version")
            || contains_ascii_icase(t, "sessions")
            || contains_ascii_icase(t, "explicit")
            || contains_ascii_icase(t, "clean")
            || contains_ascii_icase(t, "soundtrack")
            || starts_with_ascii_icase(t, "from ")
            || t.eq_ignore_ascii_case("single")
            || t.eq_ignore_ascii_case("ep")
            || t.eq_ignore_ascii_case("ost")
    } else {
        starts_with_ascii_icase(t, "feat.")
            || starts_with_ascii_icase(t, "feat ")
            || starts_with_ascii_icase(t, "ft.")
            || starts_with_ascii_icase(t, "ft ")
            || starts_with_ascii_icase(t, "featuring ")
            || starts_with_ascii_icase(t, "with ")
            || starts_with_ascii_icase(t, "from ")
            || contains_ascii_icase(t, "remaster")
            || contains_ascii_icase(t, "full version")
            || contains_ascii_icase(t, "radio edit")
            || contains_ascii_icase(t, "album version")
            || contains_ascii_icase(t, "official")
            || contains_ascii_icase(t, "lyric")
            || contains_ascii_icase(t, "explicit")
            || contains_ascii_icase(t, "clean")
            || t.eq_ignore_ascii_case("single")
            || t.eq_ignore_ascii_case("audio")
    }
}

fn strip_noise_suffixes(raw: &str, mode_album: bool) -> String {
    let mut s = raw.trim().to_string();
    loop {
        let next_s: Option<String> = {
            let trimmed = s.trim_end();
            let mut found = None;
            for (open, close) in [('(', ')'), ('[', ']')] {
                if trimmed.ends_with(close)
                    && let Some(open_idx) = trimmed.rfind(open)
                {
                    let inner = &trimmed[open_idx + 1..trimmed.len() - 1];
                    let head = trimmed[..open_idx].trim_end();
                    if !head.is_empty() && is_noise_group(inner, mode_album) {
                        found = Some(head.to_string());
                        break;
                    }
                }
            }
            if found.is_none() {
                for dash in [" - ", " – ", " — "] {
                    if let Some(pos) = trimmed.rfind(dash) {
                        let tail = trimmed[pos + dash.len()..].trim();
                        let head = trimmed[..pos].trim_end();
                        if !head.is_empty() && is_noise_group(tail, mode_album) {
                            found = Some(head.to_string());
                            break;
                        }
                    }
                }
            }
            found
        };
        if let Some(updated) = next_s {
            s = updated;
        } else {
            break;
        }
    }
    let mut out = String::with_capacity(s.len());
    let mut prev_space = false;
    for ch in s.trim().chars() {
        if ch.is_whitespace() {
            if !prev_space {
                out.push(' ');
                prev_space = true;
            }
        } else {
            out.push(ch);
            prev_space = false;
        }
    }
    out.trim_matches(|c: char| c.is_whitespace() || matches!(c, '-' | '–' | '—' | '·' | '•'))
        .to_string()
}

/// Cleaned album display name without edition noise (`(Deluxe)`, `(Remastered)`, `- Single`).
pub fn clean_album_display(raw: &str) -> String {
    strip_noise_suffixes(raw, true)
}

/// Canonical lowercase album grouping key.
pub fn canonical_album_key(raw: &str) -> String {
    clean_album_display(raw).to_lowercase()
}

/// Canonical lowercase track title key for cross-source dedup and single detection.
pub fn canonical_title_key(raw: &str) -> String {
    strip_noise_suffixes(raw, false).to_lowercase()
}

/// True when an album label is empty, generic, or scraped UI noise rather than a real album name.
pub fn is_bogus_or_generic_album(raw: &str) -> bool {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return true;
    }
    let low = trimmed.to_ascii_lowercase();
    matches!(
        low.as_str(),
        "unknown album"
            | "unknown"
            | "youtube music"
            | "youtube music radio"
            | "music video"
            | "spotify"
            | "local music"
            | "audio"
            | "trending"
            | "quick picks"
            | "single"
            | "singles"
            | "discover"
            | "radio"
    ) || low.contains(" likes")
        || low.contains(" views")
        || low.contains(" plays")
        || low.contains(" watching")
        || low.contains(" subscribers")
}

/// True when `(raw_album, raw_title)` represents a standalone single, EP tag, or placeholder rather
/// than a full studio album (matches Spotify's album vs. single separation).
pub fn is_single_release(raw_album: &str, raw_title: &str) -> bool {
    if is_bogus_or_generic_album(raw_album) {
        return true;
    }
    let trimmed = raw_album.trim();
    if ends_with_ascii_icase(trimmed, "- single")
        || ends_with_ascii_icase(trimmed, "(single)")
        || ends_with_ascii_icase(trimmed, "[single]")
        || ends_with_ascii_icase(trimmed, "· single")
        || ends_with_ascii_icase(trimmed, "- ep")
        || ends_with_ascii_icase(trimmed, "(ep)")
    {
        return true;
    }
    let ca = canonical_album_key(trimmed);
    if ca.is_empty() {
        return true;
    }
    let ct = canonical_title_key(raw_title);
    if !ct.is_empty() {
        if ca == ct {
            return true;
        }
        // Double-A-side single format: `"hate this city / goodbye to love"`
        if trimmed.contains(" / ")
            && trimmed
                .split(" / ")
                .any(|part| !part.trim().is_empty() && canonical_title_key(part) == ct)
        {
            return true;
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metadata_normalization_merges_deluxe_splits_artists_and_detects_singles() {
        assert_eq!(clean_artist_display("Bruno Mars · Single"), "Bruno Mars");
        assert_eq!(clean_artist_display("Payung Teduh - Topic"), "Payung Teduh");
        assert_eq!(
            split_track_artists("Ariana Grande, Nicki Minaj"),
            vec!["Ariana Grande", "Nicki Minaj"]
        );
        assert_eq!(
            split_track_artists("Kendrick Lamar & SZA"),
            vec!["Kendrick Lamar", "SZA"]
        );
        assert_eq!(primary_artist_display("24kGoldn, iann dior"), "24kGoldn");
        assert_eq!(
            canonical_album_key("Long Way Down (Deluxe)"),
            canonical_album_key("Long Way Down")
        );
        assert_eq!(
            canonical_album_key("Know-It-All (Deluxe Edition)"),
            "know-it-all"
        );
        assert!(is_single_release("Attention", "Attention"));
        assert!(is_single_release(
            "All the Stars",
            "All The Stars (From \"Black Panther: The Album\")"
        ));
        assert!(is_single_release(
            "hate this city / goodbye to love",
            "goodbye to love"
        ));
        assert!(is_single_release(
            "YouTube Music",
            "Calling All My Lovelies"
        ));
        assert!(!is_single_release("Safe Haven", "Dandelions"));
        assert!(!is_single_release(
            "Dunia Batas",
            "Untuk Perempuan Yang Sedang Di Pelukan"
        ));
    }

    #[test]
    fn ascii_icase_matchers_handle_empty_mixed_case_and_utf8() {
        assert_eq!(find_ascii_icase("Die With A Smile", ""), Some(0));
        assert_eq!(find_ascii_icase("Die With A Smile", "with a"), Some(4));
        assert!(contains_ascii_icase("Bohemian Rhapsody", "RHAPSODY"));
        assert!(!contains_ascii_icase("Short", "LongerNeedle"));
        assert!(starts_with_ascii_icase("HTTPS://Example.com", "https://"));
        assert!(!starts_with_ascii_icase("ht", "https://"));
        assert!(ends_with_ascii_icase("Bruno Mars Radio", " radio"));
        assert!(!ends_with_ascii_icase("Hi", " radio"));
        assert_eq!(
            find_ascii_icase("Café (Official Video)", " (official"),
            Some(5)
        );
        assert_eq!(cmp_ascii_icase("bruno mars", "Bruno Mars"), Ordering::Equal);
        assert_eq!(cmp_ascii_icase("Alpha", "beta"), Ordering::Less);
        assert_eq!(cmp_ascii_icase("Abc", "ab"), Ordering::Greater);
    }
}
