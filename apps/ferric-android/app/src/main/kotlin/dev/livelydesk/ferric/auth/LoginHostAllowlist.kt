package dev.livelydesk.ferric.auth

import java.net.URI

enum class WebLoginTarget {
    SPOTIFY,
    YOUTUBE_MUSIC,
}

/**
 * Pure JVM-testable URL & domain allowlist for isolated WebView login and silent token refresh.
 * Mirrors Ferric Desktop `google_login.rs` fail-closed navigation controls.
 */
object LoginHostAllowlist {
    const val GOOGLE_YTM_LOGIN_URL: String =
        "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"
    const val YTM_ORIGIN: String = "https://music.youtube.com"
    const val SPOTIFY_LOGIN_URL: String =
        "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
    const val SPOTIFY_ORIGIN: String = "https://open.spotify.com"

    private val GOOGLE_ALLOWED_DOMAINS = listOf(
        "google.com",
        "youtube.com",
        "gstatic.com",
        "googleapis.com",
        "googleusercontent.com",
        "recaptcha.net",
    )

    private val SPOTIFY_ALLOWED_DOMAINS = listOf(
        "spotify.com",
        "spotifycdn.com",
        "scdn.co",
        "google.com",
        "gstatic.com",
        "googleapis.com",
        "apple.com",
        "facebook.com",
        "fbcdn.net",
        "recaptcha.net",
        "hcaptcha.com",
        "arkoselabs.com",
    )

    private val SPOTIFY_SILENT_ALLOWED_DOMAINS = listOf(
        "spotify.com",
        "spotifycdn.com",
        "scdn.co",
    )

    fun hostMatchesDomain(host: String, domain: String): Boolean {
        val h = host.lowercase()
        val d = domain.lowercase()
        return h == d || (h.length > d.length && h.endsWith(".$d"))
    }

    fun isExactOrigin(rawUrl: String?, expectedOrigin: String): Boolean {
        val url = rawUrl?.trim() ?: return false
        if (url.isEmpty()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val exp = runCatching { URI(expectedOrigin) }.getOrNull() ?: return false
        val uriScheme = uri.scheme?.lowercase() ?: return false
        val expScheme = exp.scheme?.lowercase() ?: return false
        val uriHost = uri.host?.lowercase()?.trimEnd('.') ?: return false
        val expHost = exp.host?.lowercase()?.trimEnd('.') ?: return false
        if (uriScheme != expScheme || uriHost != expHost) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val uriPort = if (uri.port > 0) uri.port else if (uriScheme == "https") 443 else 80
        val expPort = if (exp.port > 0) exp.port else if (expScheme == "https") 443 else 80
        return uriPort == expPort
    }

    private fun isRawIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        return parts.isNotEmpty() && parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } }
    }

    private fun isAllowedUrlForDomains(rawUrl: String?, allowedDomains: List<String>): Boolean {
        val url = rawUrl?.trim() ?: return false
        if (url.isEmpty()) return false
        if (url.equals("about:blank", ignoreCase = true)) return true
        if (url.any { it.code < 0x20 || it == ' ' || it == '\\' }) return false
        if (!url.startsWith("https://", ignoreCase = true)) return false

        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.isEmpty() || isRawIpLiteral(host)) return false

        return allowedDomains.any { hostMatchesDomain(host, it) }
    }

    fun isAllowedNavigationUrl(target: WebLoginTarget, rawUrl: String?): Boolean {
        val allowed = when (target) {
            WebLoginTarget.YOUTUBE_MUSIC -> GOOGLE_ALLOWED_DOMAINS
            WebLoginTarget.SPOTIFY -> SPOTIFY_ALLOWED_DOMAINS
        }
        return isAllowedUrlForDomains(rawUrl, allowed)
    }

    fun isAllowedSilentSpotifyUrl(rawUrl: String?): Boolean =
        isAllowedUrlForDomains(rawUrl, SPOTIFY_SILENT_ALLOWED_DOMAINS)

    fun extractCookieValue(cookieHeader: String?, name: String): String? {
        if (cookieHeader.isNullOrBlank()) return null
        val target = name.trim()
        for (part in cookieHeader.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = part.substring(0, eq).trim()
            if (k == target) {
                val v = part.substring(eq + 1).trim()
                if (v.isNotEmpty()) return v
            }
        }
        return null
    }

    fun extractSapisid(cookieHeader: String?): String? =
        extractCookieValue(cookieHeader, "__Secure-3PAPISID")
            ?: extractCookieValue(cookieHeader, "SAPISID")
            ?: extractCookieValue(cookieHeader, "__Secure-1PAPISID")

    fun extractSpDc(cookieHeader: String?): String? =
        extractCookieValue(cookieHeader, "sp_dc")

    fun parseAccessTokenFromJson(rawJsResult: String?): String? {
        if (rawJsResult.isNullOrBlank()) return null
        val trimmed = rawJsResult.trim()
        if (trimmed == "null" || trimmed.isEmpty()) return null
        // evaluateJavascript returns a JSON-encoded string literal; unquote cleanly.
        val unescaped = if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
            trimmed.substring(1, trimmed.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        } else {
            trimmed
        }
        if (unescaped.contains("\"isAnonymous\":true") || unescaped.contains("\"isAnonymous\": true")) {
            return null
        }
        val match = Regex("\"accessToken\"\\s*:\\s*\"([^\"]{20,})\"").find(unescaped) ?: return null
        return match.groupValues[1]
    }

    fun parseAccessTokenExpiryMsFromJson(rawJsResult: String?): Long {
        if (rawJsResult.isNullOrBlank()) return 0L
        val trimmed = rawJsResult.trim()
        if (trimmed == "null" || trimmed.isEmpty()) return 0L
        val unescaped = if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
            trimmed.substring(1, trimmed.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        } else {
            trimmed
        }
        val match = Regex("\"accessTokenExpirationTimestampMs\"\\s*:\\s*(\\d{10,16})").find(unescaped)
            ?: return 0L
        return match.groupValues[1].toLongOrNull() ?: 0L
    }

    const val SPOTIFY_TOKEN_HOOK_JS: String = """
(() => {
  if (window.__ferricTokenHook) return;
  window.__ferricTokenHook = true;
  window.__ferricToken = null;
  window.__ferricAnonSession = false;
  const isTokenUrl = (u) => {
    try { return /(\/api\/token|get_access_token|\/token)/.test(String(u)); } catch (e) { return false; }
  };
  const isSpotifyApiUrl = (u) => {
    try {
      const s = String(u || '');
      return s.startsWith('/') || /^https:\/\/([a-z0-9-]+\.)?spotify\.com\//i.test(s);
    } catch (e) { return false; }
  };
  const onPlayer = () => {
    try { return location.hostname === 'open.spotify.com'; } catch (e) { return false; }
  };
  const isAnonSession = () => {
    if (window.__ferricAnonSession) return true;
    try {
      const sessEl = document.getElementById('session');
      if (sessEl && sessEl.textContent) {
        const parsed = JSON.parse(sessEl.textContent);
        if (parsed && parsed.isAnonymous === true) {
          window.__ferricAnonSession = true;
          return true;
        }
      }
    } catch (e) {}
    return false;
  };
  const setToken = (text) => {
    if (!onPlayer() || typeof text !== 'string' || text.length > 65536) return;
    if (text.indexOf('accessToken') === -1) return;
    try {
      const parsed = JSON.parse(text);
      if (!parsed) return;
      if (parsed.isAnonymous === true) {
        window.__ferricAnonSession = true;
        return;
      }
      if (!parsed.accessToken) return;
      window.__ferricAnonSession = false;
      window.__ferricToken = text;
    } catch (e) {}
  };
  const setBearer = (value, reqUrl) => {
    if (!onPlayer() || typeof value !== 'string' || isAnonSession()) return;
    if (reqUrl && !isSpotifyApiUrl(reqUrl)) return;
    const match = /^Bearer\s+(.+)$/i.exec(value.trim());
    if (!match) return;
    const token = match[1].trim();
    if (token.length < 20) return;
    if (!window.__ferricToken) {
      window.__ferricToken = JSON.stringify({ accessToken: token, isAnonymous: false, source: 'bearer' });
    }
  };
  const readHeaders = (headers, reqUrl) => {
    try {
      if (!headers) return;
      if (typeof headers.get === 'function') { setBearer(headers.get('authorization'), reqUrl); return; }
      if (Array.isArray(headers)) {
        headers.forEach((pair) => {
          if (pair && String(pair[0]).toLowerCase() === 'authorization') setBearer(pair[1], reqUrl);
        });
        return;
      }
      Object.keys(headers).forEach((k) => {
        if (k.toLowerCase() === 'authorization') setBearer(headers[k], reqUrl);
      });
    } catch (e) {}
  };
  const originalFetch = window.fetch;
  if (originalFetch) {
    window.fetch = function (input, init) {
      const url = (input && input.url) || input;
      try {
        if (input && typeof input === 'object' && input.headers) readHeaders(input.headers, url);
        if (init && init.headers) readHeaders(init.headers, url);
      } catch (e) {}
      const pending = originalFetch.apply(this, arguments);
      if (isTokenUrl(url)) {
        pending.then((res) => res.clone().text()).then(setToken).catch(() => {});
      }
      return pending;
    };
  }
  const originalSetHeader = XMLHttpRequest.prototype.setRequestHeader;
  XMLHttpRequest.prototype.setRequestHeader = function (name, value) {
    if (String(name).toLowerCase() === 'authorization') setBearer(value, this.__ferricUrl);
    return originalSetHeader.apply(this, arguments);
  };
  const originalOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function (method, url) {
    try { this.__ferricUrl = url; } catch (e) {}
    if (isTokenUrl(url)) {
      this.addEventListener('load', () => {
        try { setToken(this.responseText); } catch (e) {}
      });
    }
    return originalOpen.apply(this, arguments);
  };
})();
"""

    const val SPOTIFY_TOKEN_READ_JS: String = """
(() => {
  if (window.__ferricToken) return window.__ferricToken;
  try {
    const sessEl = document.getElementById('session');
    if (sessEl && sessEl.textContent && sessEl.textContent.indexOf('accessToken') !== -1) {
      const parsed = JSON.parse(sessEl.textContent);
      if (parsed && parsed.accessToken && parsed.isAnonymous !== true) {
        window.__ferricToken = sessEl.textContent;
        return window.__ferricToken;
      }
    }
  } catch (e) {}
  if (!window.__ferricTokenFetching) {
    window.__ferricTokenFetching = true;
    fetch('/get_access_token?reason=transport&productType=web_player', {
      credentials: 'include',
      headers: { 'app-platform': 'WebPlayer' },
    })
      .then((res) => res.text())
      .then((body) => {
        if (body && body.indexOf('accessToken') !== -1) {
          try {
            const parsed = JSON.parse(body);
            if (parsed && parsed.accessToken && parsed.isAnonymous !== true) {
              window.__ferricToken = body;
            }
          } catch (e) {}
        }
      })
      .catch(() => {})
      .finally(() => {
        window.__ferricTokenFetching = false;
      });
  }
  return null;
})()
"""
}
