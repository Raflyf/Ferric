//! Native 1-Click Google / YouTube Music Sign-In window using Windows Edge WebView2.
//! Zero-Developer-Console sign-in flow: opens Google's official YouTube Music
//! login page, automatically captures `SAPISID` / `__Secure-3PAPISID` session cookies once
//! redirected to `music.youtube.com`, and closes the window cleanly.

use std::path::PathBuf;

#[derive(Clone)]
pub enum GoogleLoginOutcome {
    SignedIn { cookie: String, sapisid: String },
    Cancelled,
    Failed(String),
}

impl std::fmt::Debug for GoogleLoginOutcome {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::SignedIn { .. } => f.write_str("GoogleLoginOutcome::SignedIn([REDACTED])"),
            Self::Cancelled => f.write_str("GoogleLoginOutcome::Cancelled"),
            Self::Failed(err) => f
                .debug_tuple("GoogleLoginOutcome::Failed")
                .field(err)
                .finish(),
        }
    }
}

/// Result of the Spotify web-session sign-in window.
#[derive(Clone)]
pub enum SpotifyLoginOutcome {
    /// `sp_dc` session cookie plus the access-token JSON fetched inside the signed-in page.
    SignedIn {
        sp_dc: String,
        token_json: String,
    },
    Cancelled,
    Failed(String),
}

impl std::fmt::Debug for SpotifyLoginOutcome {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::SignedIn { .. } => f.write_str("SpotifyLoginOutcome::SignedIn([REDACTED])"),
            Self::Cancelled => f.write_str("SpotifyLoginOutcome::Cancelled"),
            Self::Failed(err) => f
                .debug_tuple("SpotifyLoginOutcome::Failed")
                .field(err)
                .finish(),
        }
    }
}

/// Which service the shared WebView2 login window is driving.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum LoginTarget {
    GoogleYtm,
    Spotify,
}

/// Internal payload handed from the login window thread back to the caller.
pub(crate) enum LoginPayload {
    Cookie(String),
    /// Spotify only: captured `sp_dc` cookie plus the token JSON fetched from inside the
    /// signed-in page context.
    SpotifySession {
        cookie: String,
        token_json: String,
    },
    Cancelled,
    Failed(String),
}

/// Launch the interactive Google sign-in window on a dedicated STA thread so the main UI stays fluid.
pub fn launch_google_ytm_login_window<F>(
    profile_dir: PathBuf,
    clear_existing_cookies: bool,
    on_done: F,
) where
    F: FnOnce(GoogleLoginOutcome) + Send + 'static,
{
    imp::launch(profile_dir, clear_existing_cookies, on_done);
}

/// Launch the Spotify web-player sign-in window and capture the `sp_dc` session cookie.
///
/// This path needs no Client ID and no developer app: the user signs in to Spotify's own web
/// player, and the resulting session cookie is exchanged for a token in `ferric_providers`.
pub fn launch_spotify_login_window<F>(
    profile_dir: PathBuf,
    clear_existing_cookies: bool,
    on_done: F,
) where
    F: FnOnce(SpotifyLoginOutcome) + Send + 'static,
{
    #[cfg(target_os = "windows")]
    {
        if crate::spotify_browser_login::browser_available() {
            crate::spotify_browser_login::launch(profile_dir, clear_existing_cookies, on_done);
            return;
        }
    }
    imp::launch_spotify(profile_dir, clear_existing_cookies, on_done);
}

/// Silently refresh Spotify's 1-hour web-player `accessToken` in a hidden offscreen WebView2
/// using the persisted 1-year `sp_dc` cookie so users never have to re-sign in every hour.
pub fn refresh_spotify_token_silently<F>(profile_dir: PathBuf, saved_sp_dc: String, on_done: F)
where
    F: FnOnce(SpotifyLoginOutcome) + Send + 'static,
{
    imp::refresh_spotify_silently(profile_dir, saved_sp_dc, on_done);
}

#[cfg(target_os = "windows")]
mod imp {
    use super::{LoginPayload, LoginTarget, SpotifyLoginOutcome};
    use ferric_providers::spotify_web::extract_sp_dc;
    use ferric_providers::ytmusic::extract_sapisid_from_cookie;
    use std::cell::{Cell, RefCell};
    use std::path::{Path, PathBuf};
    use std::ptr;
    use std::rc::Rc;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::mpsc;
    use std::thread;
    use webview2_com::Microsoft::Web::WebView2::Win32::{
        COREWEBVIEW2_PERMISSION_STATE_DENY, CreateCoreWebView2EnvironmentWithOptions,
        ICoreWebView2, ICoreWebView2_2, ICoreWebView2Controller, ICoreWebView2EnvironmentOptions,
        ICoreWebView2Settings3, ICoreWebView2Settings4,
    };
    use webview2_com::{
        AddScriptToExecuteOnDocumentCreatedCompletedHandler, CoTaskMemPWSTR,
        CreateCoreWebView2ControllerCompletedHandler,
        CreateCoreWebView2EnvironmentCompletedHandler, ExecuteScriptCompletedHandler,
        GetCookiesCompletedHandler, NavigationCompletedEventHandler,
        NavigationStartingEventHandler, NewWindowRequestedEventHandler,
        PermissionRequestedEventHandler, SourceChangedEventHandler, take_pwstr,
    };
    use windows::Win32::Foundation::{E_POINTER, HINSTANCE, HWND, LPARAM, LRESULT, RECT, WPARAM};
    use windows::Win32::Graphics::Gdi::UpdateWindow;
    use windows::Win32::System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx, CoUninitialize};
    use windows::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows::Win32::UI::WindowsAndMessaging::{
        CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW, GWLP_USERDATA,
        GetClientRect, GetMessageW, GetSystemMetrics, GetWindowLongPtrW, IsWindow, KillTimer, MSG,
        PostMessageW, PostQuitMessage, RegisterClassW, SM_CXSCREEN, SM_CYSCREEN, SW_SHOW, SetTimer,
        SetWindowLongPtrW, ShowWindow, TranslateMessage, WM_CLOSE, WM_DESTROY, WM_SIZE, WM_TIMER,
        WNDCLASSW, WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW, WS_OVERLAPPEDWINDOW,
    };
    use windows::core::{Interface, PCWSTR, PWSTR, w};

    const GOOGLE_YTM_LOGIN_URL: &str = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F";
    const YTM_COOKIE_URI: &str = "https://music.youtube.com";
    const YTM_COOKIE_HOST: &str = "music.youtube.com";
    const SPOTIFY_LOGIN_URL: &str =
        "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F";
    const SPOTIFY_COOKIE_URI: &str = "https://open.spotify.com";
    const SPOTIFY_COOKIE_HOST: &str = "open.spotify.com";
    const COOKIE_POLL_TIMER_ID: usize = 1001;

    /// Installed on every Spotify document before the first navigation. The web player computes
    /// its own per-session token challenge inside obfuscated JS; re-issuing the endpoint call from
    /// outside that code path returns HTML. Hooking the player's own `fetch`/XHR responses keeps
    /// the challenge where Spotify expects it in the request and only records the resulting JSON.
    pub(crate) const SPOTIFY_TOKEN_HOOK_JS: &str = r#"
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
"#;

    /// Synchronously polls the token captured by `SPOTIFY_TOKEN_HOOK_JS` (or embedded inside
    /// Spotify's SSR `<script id="session">` JSON), kicking off one background `/get_access_token`
    /// fetch if neither has populated `window.__ferricToken` yet.
    const SPOTIFY_TOKEN_READ_JS: &str = r#"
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
"#;

    impl LoginTarget {
        const fn login_url(self) -> &'static str {
            match self {
                Self::GoogleYtm => GOOGLE_YTM_LOGIN_URL,
                Self::Spotify => SPOTIFY_LOGIN_URL,
            }
        }

        const fn cookie_uri(self) -> &'static str {
            match self {
                Self::GoogleYtm => YTM_COOKIE_URI,
                Self::Spotify => SPOTIFY_COOKIE_URI,
            }
        }

        const fn cookie_host(self) -> &'static str {
            match self {
                Self::GoogleYtm => YTM_COOKIE_HOST,
                Self::Spotify => SPOTIFY_COOKIE_HOST,
            }
        }

        const fn thread_name(self) -> &'static str {
            match self {
                Self::GoogleYtm => "ferric-google-login",
                Self::Spotify => "ferric-spotify-login",
            }
        }

        const fn window_title(self) -> PCWSTR {
            match self {
                Self::GoogleYtm => w!("Sign in to YouTube Music - Ferric"),
                Self::Spotify => w!("Sign in to Spotify - Ferric"),
            }
        }
    }

    static INTERACTIVE_LOGIN_OPEN: AtomicBool = AtomicBool::new(false);
    static SILENT_REFRESH_OPEN: AtomicBool = AtomicBool::new(false);

    type DoneSlot = Rc<RefCell<Option<Box<dyn FnOnce(LoginPayload) + Send>>>>;

    struct OpenFlagGuard(&'static AtomicBool);
    impl Drop for OpenFlagGuard {
        fn drop(&mut self) {
            self.0.store(false, Ordering::SeqCst);
        }
    }

    struct ComGuard;
    impl Drop for ComGuard {
        fn drop(&mut self) {
            // SAFETY: Matches successful `CoInitializeEx` on this thread.
            unsafe { CoUninitialize() };
        }
    }

    struct LoginWindowState {
        controller: ICoreWebView2Controller,
        webview: ICoreWebView2,
        done_cb: DoneSlot,
        capture_in_flight: Rc<Cell<bool>>,
        destroyed: Rc<Cell<bool>>,
        token_poll_ticks: Rc<Cell<u32>>,
        silent_mode: bool,
        silent_total_ticks: Rc<Cell<u32>>,
        target: LoginTarget,
    }

    fn emit_once(slot: &DoneSlot, outcome: LoginPayload) {
        if let Some(cb) = slot.borrow_mut().take() {
            cb(outcome);
        }
    }

    fn is_exact_https_host(url: &str, expected_host: &str) -> bool {
        if url
            .bytes()
            .any(|b| b.is_ascii_control() || b == b' ' || b == b'\\')
        {
            return false;
        }
        let Some(rest) = url.strip_prefix("https://") else {
            return false;
        };
        let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
        authority.eq_ignore_ascii_case(expected_host)
    }

    fn host_matches_domain(host: &str, domain: &str) -> bool {
        host == domain
            || (host.len() > domain.len()
                && host.ends_with(domain)
                && host.as_bytes()[host.len() - domain.len() - 1] == b'.')
    }

    fn is_public_https_url_common(url: &str) -> Option<String> {
        if url
            .bytes()
            .any(|b| b.is_ascii_control() || b == b' ' || b == b'\\')
        {
            return None;
        }
        let rest = url.strip_prefix("https://")?;
        let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
        if authority.is_empty() || authority.contains('@') {
            return None;
        }
        let host = if let Some(inner) = authority.strip_prefix('[') {
            let (v6_host, tail) = inner.split_once(']')?;
            if !tail.is_empty() && !tail.starts_with(':') {
                return None;
            }
            v6_host.to_ascii_lowercase()
        } else {
            authority
                .split(':')
                .next()
                .unwrap_or("")
                .trim_end_matches('.')
                .to_ascii_lowercase()
        };
        if host.is_empty()
            || host == "localhost"
            || host.ends_with(".localhost")
            || host.ends_with(".local")
            || host.ends_with(".internal")
            || !host
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b':'))
        {
            return None;
        }
        // Reject decimal/hex/octal shorthand IPs (e.g. 2130706433, 0x7f000001) that Windows/Chromium resolve.
        if !host.contains(':')
            && host.split('.').all(|lbl| {
                !lbl.is_empty()
                    && (lbl.starts_with("0x") || lbl.bytes().all(|b| b.is_ascii_digit()))
            })
            && host.parse::<std::net::Ipv4Addr>().is_err()
        {
            return None;
        }
        if let Ok(ip) = host.parse::<std::net::IpAddr>() {
            let is_public_v4 = |v4: std::net::Ipv4Addr| {
                let o = v4.octets();
                let is_cgnat = o[0] == 100 && (o[1] & 0xC0) == 64;
                !v4.is_loopback()
                    && !v4.is_private()
                    && !v4.is_link_local()
                    && !v4.is_unspecified()
                    && !v4.is_multicast()
                    && !v4.is_broadcast()
                    && !is_cgnat
            };
            let ok = match ip {
                std::net::IpAddr::V4(v4) => is_public_v4(v4),
                std::net::IpAddr::V6(v6) => {
                    if let Some(mapped) = v6.to_ipv4_mapped() {
                        is_public_v4(mapped)
                    } else if let Some(compat) = v6.to_ipv4() {
                        is_public_v4(compat)
                    } else {
                        !v6.is_loopback()
                            && !v6.is_unspecified()
                            && !v6.is_multicast()
                            && (v6.segments()[0] & 0xffc0) != 0xfe80
                            && (v6.segments()[0] & 0xfe00) != 0xfc00
                    }
                }
            };
            if !ok {
                return None;
            }
        }
        Some(host)
    }

    fn is_safe_login_navigation_url(target: LoginTarget, url: &str) -> bool {
        if url.eq_ignore_ascii_case("about:blank") {
            return true;
        }
        let Some(host) = is_public_https_url_common(url) else {
            return false;
        };
        // Reject raw IP literals for OAuth/Web login top-level navigation.
        if host.parse::<std::net::IpAddr>().is_ok() {
            return false;
        }
        match target {
            LoginTarget::GoogleYtm => [
                "google.com",
                "youtube.com",
                "gstatic.com",
                "googleapis.com",
                "googleusercontent.com",
                "recaptcha.net",
            ]
            .iter()
            .any(|d| host_matches_domain(&host, d)),
            LoginTarget::Spotify => [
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
            ]
            .iter()
            .any(|d| host_matches_domain(&host, d)),
        }
    }

    fn is_safe_login_frame_url(url: &str) -> bool {
        if url.eq_ignore_ascii_case("about:blank") || url.eq_ignore_ascii_case("about:srcdoc") {
            return true;
        }
        is_public_https_url_common(url).is_some()
    }

    pub fn launch<F>(profile_dir: PathBuf, clear_existing_cookies: bool, on_done: F)
    where
        F: FnOnce(super::GoogleLoginOutcome) + Send + 'static,
    {
        launch_for(
            LoginTarget::GoogleYtm,
            profile_dir,
            clear_existing_cookies,
            None,
            Box::new(move |payload| {
                let outcome = match payload {
                    LoginPayload::Cookie(cookie) => match extract_sapisid_from_cookie(&cookie) {
                        Some(sapisid) => super::GoogleLoginOutcome::SignedIn { cookie, sapisid },
                        None => super::GoogleLoginOutcome::Failed(
                            "Google cookies captured but SAPISID was missing".to_string(),
                        ),
                    },
                    LoginPayload::Cancelled => super::GoogleLoginOutcome::Cancelled,
                    LoginPayload::Failed(err) => super::GoogleLoginOutcome::Failed(err),
                    LoginPayload::SpotifySession { .. } => super::GoogleLoginOutcome::Failed(
                        "Unexpected Spotify session payload in the Google flow".to_string(),
                    ),
                };
                on_done(outcome);
            }),
        );
    }

    pub fn launch_spotify<F>(profile_dir: PathBuf, clear_existing_cookies: bool, on_done: F)
    where
        F: FnOnce(SpotifyLoginOutcome) + Send + 'static,
    {
        launch_for(
            LoginTarget::Spotify,
            profile_dir,
            clear_existing_cookies,
            None,
            Box::new(move |payload| {
                let outcome = match payload {
                    LoginPayload::SpotifySession { cookie, token_json } => {
                        match extract_sp_dc(&cookie) {
                            Some(sp_dc) => SpotifyLoginOutcome::SignedIn { sp_dc, token_json },
                            None => SpotifyLoginOutcome::Failed(
                                "Spotify cookies captured but sp_dc was missing".to_string(),
                            ),
                        }
                    }
                    LoginPayload::Cookie(_) => SpotifyLoginOutcome::Failed(
                        "Spotify session did not return an access token".to_string(),
                    ),
                    LoginPayload::Cancelled => SpotifyLoginOutcome::Cancelled,
                    LoginPayload::Failed(err) => SpotifyLoginOutcome::Failed(err),
                };
                on_done(outcome);
            }),
        );
    }

    pub fn refresh_spotify_silently<F>(profile_dir: PathBuf, saved_sp_dc: String, on_done: F)
    where
        F: FnOnce(SpotifyLoginOutcome) + Send + 'static,
    {
        let raw_val = extract_sp_dc(&saved_sp_dc).unwrap_or_else(|| {
            let trimmed = saved_sp_dc.trim();
            if !trimmed.is_empty() && !trimmed.contains(';') && !trimmed.contains('=') {
                trimmed.to_string()
            } else {
                String::new()
            }
        });
        if raw_val.is_empty() {
            on_done(SpotifyLoginOutcome::Failed(
                "No saved Spotify sp_dc cookie available".to_string(),
            ));
            return;
        }
        let silent_dir = profile_dir
            .parent()
            .map(|p| p.join("spotify_silent_profile"))
            .unwrap_or(profile_dir);
        launch_for(
            LoginTarget::Spotify,
            silent_dir,
            false,
            Some(raw_val),
            Box::new(move |payload| {
                let outcome = match payload {
                    LoginPayload::SpotifySession { cookie, token_json } => {
                        match extract_sp_dc(&cookie) {
                            Some(sp_dc) => SpotifyLoginOutcome::SignedIn { sp_dc, token_json },
                            None => SpotifyLoginOutcome::Failed(
                                "Spotify session expired; please sign in again".to_string(),
                            ),
                        }
                    }
                    LoginPayload::Cookie(_) => SpotifyLoginOutcome::Failed(
                        "Silent Spotify refresh did not return a token".to_string(),
                    ),
                    LoginPayload::Cancelled => {
                        SpotifyLoginOutcome::Failed("Spotify silent refresh cancelled".to_string())
                    }
                    LoginPayload::Failed(err) => SpotifyLoginOutcome::Failed(err),
                };
                on_done(outcome);
            }),
        );
    }

    fn launch_for(
        target: LoginTarget,
        profile_dir: PathBuf,
        clear_existing_cookies: bool,
        silent_sp_dc: Option<String>,
        on_done: Box<dyn FnOnce(LoginPayload) + Send>,
    ) {
        let gate: &'static AtomicBool = if silent_sp_dc.is_some() {
            &SILENT_REFRESH_OPEN
        } else {
            &INTERACTIVE_LOGIN_OPEN
        };
        if gate
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            let msg = if silent_sp_dc.is_some() {
                "Silent Spotify refresh is already running."
            } else {
                "A sign-in window is already open."
            };
            on_done(LoginPayload::Failed(msg.to_string()));
            return;
        }

        let on_done_slot = std::sync::Arc::new(std::sync::Mutex::new(Some(on_done)));
        let on_done_thread = std::sync::Arc::clone(&on_done_slot);
        let spawn_res = thread::Builder::new()
            .name(target.thread_name().to_string())
            .spawn(move || {
                let _open_guard = OpenFlagGuard(gate);
                let Some(cb) = on_done_thread
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .take()
                else {
                    return;
                };
                let done_cb: DoneSlot = Rc::new(RefCell::new(Some(cb)));
                if let Err(err) = run_login_window(
                    &profile_dir,
                    clear_existing_cookies,
                    silent_sp_dc.as_deref(),
                    target,
                    Rc::clone(&done_cb),
                ) {
                    emit_once(&done_cb, LoginPayload::Failed(err));
                } else {
                    emit_once(&done_cb, LoginPayload::Cancelled);
                }
            });

        if let Err(err) = spawn_res {
            gate.store(false, Ordering::SeqCst);
            if let Some(cb) = on_done_slot
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .take()
            {
                cb(LoginPayload::Failed(format!(
                    "Could not start sign-in window: {err}"
                )));
            }
        }
    }

    unsafe fn harden_login_webview(wv: &ICoreWebView2, target: LoginTarget) {
        // SAFETY: STA-thread COM settings & handlers on our login WebView2 instance.
        unsafe {
            if let Ok(settings) = wv.Settings() {
                let _ = settings.SetAreDevToolsEnabled(false);
                let _ = settings.SetAreDefaultContextMenusEnabled(false);
                let _ = settings.SetIsStatusBarEnabled(false);
                let _ = settings.SetAreHostObjectsAllowed(false);
                let _ = settings.SetIsWebMessageEnabled(false);
                if let Ok(s3) = settings.cast::<ICoreWebView2Settings3>() {
                    let _ = s3.SetAreBrowserAcceleratorKeysEnabled(false);
                }
                if let Ok(s4) = settings.cast::<ICoreWebView2Settings4>() {
                    let _ = s4.SetIsPasswordAutosaveEnabled(false);
                    let _ = s4.SetIsGeneralAutofillEnabled(false);
                }
            }

            let new_win_handler = NewWindowRequestedEventHandler::create(Box::new(|_, args| {
                if let Some(a) = args {
                    let _ = a.SetHandled(true);
                }
                Ok(())
            }));
            let mut nw_tok = 0_i64;
            let _ = wv.add_NewWindowRequested(&new_win_handler, &mut nw_tok);

            let perm_handler = PermissionRequestedEventHandler::create(Box::new(|_, args| {
                if let Some(a) = args {
                    let _ = a.SetState(COREWEBVIEW2_PERMISSION_STATE_DENY);
                }
                Ok(())
            }));
            let mut perm_tok = 0_i64;
            let _ = wv.add_PermissionRequested(&perm_handler, &mut perm_tok);

            let nav_start_handler =
                NavigationStartingEventHandler::create(Box::new(move |_, args| {
                    if let Some(a) = args {
                        let mut uri_raw = PWSTR(ptr::null_mut());
                        let allowed = if a.Uri(&mut uri_raw).is_ok() {
                            let uri = take_pwstr(uri_raw);
                            is_safe_login_navigation_url(target, &uri)
                        } else {
                            false
                        };
                        if !allowed {
                            let _ = a.SetCancel(true);
                        }
                    }
                    Ok(())
                }));
            let mut ns_tok = 0_i64;
            let _ = wv.add_NavigationStarting(&nav_start_handler, &mut ns_tok);

            let frame_nav_handler = NavigationStartingEventHandler::create(Box::new(|_, args| {
                if let Some(a) = args {
                    let mut uri_raw = PWSTR(ptr::null_mut());
                    let allowed = if a.Uri(&mut uri_raw).is_ok() {
                        let uri = take_pwstr(uri_raw);
                        is_safe_login_frame_url(&uri)
                    } else {
                        false
                    };
                    if !allowed {
                        let _ = a.SetCancel(true);
                    }
                }
                Ok(())
            }));
            let mut fns_tok = 0_i64;
            let _ = wv.add_FrameNavigationStarting(&frame_nav_handler, &mut fns_tok);
        }
    }

    fn run_login_window(
        profile_dir: &Path,
        clear_existing_cookies: bool,
        silent_sp_dc: Option<&str>,
        target: LoginTarget,
        done_cb: DoneSlot,
    ) -> Result<(), String> {
        let _ = std::fs::create_dir_all(profile_dir);

        // SAFETY: Initialize single-threaded COM apartment dedicated to this WebView2 UI thread.
        let com_ok = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_ok() };
        let _com_guard = com_ok.then_some(ComGuard);

        let hinstance =
            // SAFETY: Query current process module handle for Win32 window registration.
            unsafe { GetModuleHandleW(None).ok().map(|h| HINSTANCE(h.0)) };

        let class_name = w!("FerricGoogleSignInWnd");
        let wnd_class = WNDCLASSW {
            lpfnWndProc: Some(login_wnd_proc),
            hInstance: hinstance.unwrap_or_default(),
            lpszClassName: class_name,
            ..Default::default()
        };
        // SAFETY: Registering window class (subsequent registrations safely return 0).
        unsafe {
            let _ = RegisterClassW(&wnd_class);
        }

        // Provider OAuth dialogs are cramped at popup size; use most of the screen.
        let (win_w, win_h) = unsafe {
            let sw = GetSystemMetrics(SM_CXSCREEN).max(960);
            let sh = GetSystemMetrics(SM_CYSCREEN).max(720);
            ((sw * 3 / 4).max(900), (sh * 3 / 4).max(680))
        };
        // SAFETY: Read primary screen dimensions to center the sign-in dialog.
        let (x, y) = unsafe {
            let sw = GetSystemMetrics(SM_CXSCREEN).max(win_w);
            let sh = GetSystemMetrics(SM_CYSCREEN).max(win_h);
            ((sw - win_w) / 2, (sh - win_h) / 2)
        };

        let silent_mode = silent_sp_dc.is_some();
        let ex_style = if silent_mode {
            WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE
        } else {
            Default::default()
        };

        // SAFETY: Standard top-level overlapped window owned by this thread (hidden toolwindow in silent mode).
        let hwnd = unsafe {
            CreateWindowExW(
                ex_style,
                class_name,
                target.window_title(),
                WS_OVERLAPPEDWINDOW,
                x,
                y,
                win_w,
                win_h,
                None,
                None,
                hinstance,
                None,
            )
        }
        .map_err(|e| format!("Failed to create sign-in window: {e}"))?;

        if !silent_mode {
            crate::shell::win32_style_dialog_window(hwnd.0 as isize);
            // SAFETY: Present sign-in window immediately before WebView2 finishes loading.
            unsafe {
                let _ = ShowWindow(hwnd, SW_SHOW);
                let _ = UpdateWindow(hwnd);
            }
        }

        let cleanup_hwnd = |h: HWND| {
            // SAFETY: Destroy empty sign-in window on init failure before state is attached.
            unsafe {
                let _ = DestroyWindow(h);
            }
        };

        let environment = {
            let (tx, rx) = mpsc::channel();
            let user_data_str = profile_dir.to_string_lossy().into_owned();
            if let Err(e) = CreateCoreWebView2EnvironmentCompletedHandler::wait_for_async_operation(
                Box::new(move |handler| {
                    let ud_w = CoTaskMemPWSTR::from(user_data_str.as_str());
                    // SAFETY: `ud_w` lives across the COM call; Edge WebView2 Runtime creates environment async.
                    unsafe {
                        CreateCoreWebView2EnvironmentWithOptions(
                            PCWSTR::null(),
                            *ud_w.as_ref().as_pcwstr(),
                            None::<&ICoreWebView2EnvironmentOptions>,
                            &handler,
                        )
                        .map_err(webview2_com::Error::WindowsError)
                    }
                }),
                Box::new(move |error_code, env| {
                    error_code?;
                    let _ = tx.send(env.ok_or_else(|| windows::core::Error::from(E_POINTER)));
                    Ok(())
                }),
            ) {
                cleanup_hwnd(hwnd);
                return Err(format!("Microsoft Edge WebView2 failed to start: {e}"));
            }

            match rx.recv() {
                Ok(Ok(env)) => env,
                Ok(Err(e)) => {
                    cleanup_hwnd(hwnd);
                    return Err(format!("WebView2 environment error: {e}"));
                }
                Err(_) => {
                    cleanup_hwnd(hwnd);
                    return Err("WebView2 environment callback closed".to_string());
                }
            }
        };

        let controller = {
            let (tx, rx) = mpsc::channel();
            if let Err(e) = CreateCoreWebView2ControllerCompletedHandler::wait_for_async_operation(
                Box::new(move |handler| {
                    // SAFETY: Attach WebView2 controller to our STA-owned top-level `hwnd`.
                    unsafe {
                        environment
                            .CreateCoreWebView2Controller(hwnd, &handler)
                            .map_err(webview2_com::Error::WindowsError)
                    }
                }),
                Box::new(move |error_code, ctrl| {
                    error_code?;
                    let _ = tx.send(ctrl.ok_or_else(|| windows::core::Error::from(E_POINTER)));
                    Ok(())
                }),
            ) {
                cleanup_hwnd(hwnd);
                return Err(format!("WebView2 controller creation failed: {e}"));
            }

            match rx.recv() {
                Ok(Ok(ctrl)) => ctrl,
                Ok(Err(e)) => {
                    cleanup_hwnd(hwnd);
                    return Err(format!("WebView2 controller error: {e}"));
                }
                Err(_) => {
                    cleanup_hwnd(hwnd);
                    return Err("WebView2 controller callback closed".to_string());
                }
            }
        };

        // SAFETY: Resize WebView2 surface to fill window client rect, harden settings, and obtain core interface.
        let webview = unsafe {
            let mut rect = RECT::default();
            let _ = GetClientRect(hwnd, &mut rect);
            let _ = controller.SetBounds(rect);
            let _ = controller.SetIsVisible(!silent_mode);
            let wv = match controller.CoreWebView2() {
                Ok(wv) => wv,
                Err(e) => {
                    let _ = controller.Close();
                    cleanup_hwnd(hwnd);
                    return Err(format!("CoreWebView2 unavailable: {e}"));
                }
            };
            harden_login_webview(&wv, target);
            wv
        };

        if target == LoginTarget::Spotify {
            // Register before the first navigation so every document (login, redirect,
            // web player) gets the hook ahead of the player's own token request.
            let hook_wv = webview.clone();
            let hook_js = SPOTIFY_TOKEN_HOOK_JS;
            let _ = AddScriptToExecuteOnDocumentCreatedCompletedHandler::wait_for_async_operation(
                Box::new(move |handler| {
                    // SAFETY: `hook_wv` is on this STA thread; the script outlives the COM call.
                    unsafe {
                        let js = CoTaskMemPWSTR::from(hook_js);
                        hook_wv
                            .AddScriptToExecuteOnDocumentCreated(*js.as_ref().as_pcwstr(), &handler)
                            .map_err(webview2_com::Error::WindowsError)
                    }
                }),
                Box::new(|error_code, _id| error_code),
            );
        }

        if clear_existing_cookies && let Ok(wv2) = webview.cast::<ICoreWebView2_2>() {
            // SAFETY: Clear cached cookies on explicit re-login after Sign Out.
            unsafe {
                if let Ok(cm) = wv2.CookieManager() {
                    let _ = cm.DeleteAllCookies();
                }
            }
        } else if let Some(sp_dc_val) = silent_sp_dc
            && let Ok(wv2) = webview.cast::<ICoreWebView2_2>()
        {
            // SAFETY: Seed persisted 1-year `sp_dc` cookie so silent refresh succeeds even if
            // the original sign-in happened via system Edge/Chrome instead of WebView2.
            unsafe {
                if let Ok(cm) = wv2.CookieManager() {
                    let n = CoTaskMemPWSTR::from("sp_dc");
                    let v = CoTaskMemPWSTR::from(sp_dc_val);
                    let d = CoTaskMemPWSTR::from(".spotify.com");
                    let p = CoTaskMemPWSTR::from("/");
                    if let Ok(cookie) = cm.CreateCookie(
                        *n.as_ref().as_pcwstr(),
                        *v.as_ref().as_pcwstr(),
                        *d.as_ref().as_pcwstr(),
                        *p.as_ref().as_pcwstr(),
                    ) {
                        let _ = cookie.SetIsSecure(true);
                        let _ = cookie.SetIsHttpOnly(true);
                        let _ = cm.AddOrUpdateCookie(&cookie);
                    }
                }
            }
        }

        let capture_in_flight = Rc::new(Cell::new(false));
        let destroyed = Rc::new(Cell::new(false));

        let nav_done = Rc::clone(&done_cb);
        let nav_flag = Rc::clone(&capture_in_flight);
        let nav_dead = Rc::clone(&destroyed);
        let token_poll_ticks = Rc::new(Cell::new(0_u32));
        let nav_ticks = Rc::clone(&token_poll_ticks);
        let nav_handler =
            NavigationCompletedEventHandler::create(Box::new(move |sender, _args| {
                if !nav_dead.get()
                    && let Some(wv) = sender
                {
                    try_capture_ytm_cookies(
                        hwnd, &wv, &nav_done, &nav_flag, &nav_dead, &nav_ticks, target, false,
                    );
                }
                Ok(())
            }));

        let src_done = Rc::clone(&done_cb);
        let src_flag = Rc::clone(&capture_in_flight);
        let src_dead = Rc::clone(&destroyed);
        let src_ticks = Rc::clone(&token_poll_ticks);
        let src_handler = SourceChangedEventHandler::create(Box::new(move |sender, _args| {
            if !src_dead.get()
                && let Some(wv) = sender
            {
                try_capture_ytm_cookies(
                    hwnd, &wv, &src_done, &src_flag, &src_dead, &src_ticks, target, false,
                );
            }
            Ok(())
        }));

        // Guard against user closing the window while WebView2 environment/controller initialized.
        // SAFETY: Query window validity on STA thread before attaching `Rc::into_raw` userdata.
        if !unsafe { IsWindow(Some(hwnd)).as_bool() } {
            unsafe {
                let _ = controller.Close();
            }
            return Ok(());
        }

        // SAFETY: Register event listeners, store Rc state pointer, start fallback timer, navigate.
        unsafe {
            let mut nav_token = 0_i64;
            let _ = webview.add_NavigationCompleted(&nav_handler, &mut nav_token);
            let mut src_token = 0_i64;
            let _ = webview.add_SourceChanged(&src_handler, &mut src_token);

            let state = Rc::new(LoginWindowState {
                controller,
                webview: webview.clone(),
                done_cb,
                capture_in_flight,
                destroyed,
                token_poll_ticks,
                silent_mode,
                silent_total_ticks: Rc::new(Cell::new(0_u32)),
                target,
            });
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, Rc::into_raw(state) as isize);
            let _ = SetTimer(Some(hwnd), COOKIE_POLL_TIMER_ID, 900, None);

            let start_url = if silent_mode {
                "https://open.spotify.com/"
            } else {
                target.login_url()
            };
            let login_url = CoTaskMemPWSTR::from(start_url);
            let _ = webview.Navigate(*login_url.as_ref().as_pcwstr());
        }

        // Standard Win32 STA message pump until WM_DESTROY posts WM_QUIT.
        let mut msg = MSG::default();
        loop {
            // SAFETY: Thread message loop for this STA window.
            let res = unsafe { GetMessageW(&mut msg, None, 0, 0).0 };
            if res <= 0 {
                break;
            }
            // SAFETY: Dispatch window and WebView2 COM messages.
            unsafe {
                let _ = TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }

        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    fn try_capture_ytm_cookies(
        hwnd: HWND,
        webview: &ICoreWebView2,
        done_cb: &DoneSlot,
        capture_in_flight: &Rc<Cell<bool>>,
        destroyed: &Rc<Cell<bool>>,
        token_poll_ticks: &Rc<Cell<u32>>,
        target: LoginTarget,
        is_timer_tick: bool,
    ) {
        if destroyed.get() || capture_in_flight.get() || done_cb.borrow().is_none() {
            return;
        }
        let mut src_pwstr = PWSTR(ptr::null_mut());
        // SAFETY: Query current top-level WebView URL into COM-allocated PWSTR.
        let current_url = unsafe {
            if webview.Source(&mut src_pwstr).is_err() {
                return;
            }
            take_pwstr(src_pwstr)
        };
        if !is_exact_https_host(&current_url, target.cookie_host()) {
            // Reset poll timeout while user is still authenticating on accounts.spotify.com/google.com.
            token_poll_ticks.set(0);
            return;
        }

        let Ok(wv2) = webview.cast::<ICoreWebView2_2>() else {
            return;
        };
        // SAFETY: Obtain CookieManager on STA thread.
        let Ok(cookie_manager) = (unsafe { wv2.CookieManager() }) else {
            return;
        };

        capture_in_flight.set(true);
        let done_slot = Rc::clone(done_cb);
        let flag_slot = Rc::clone(capture_in_flight);
        let dead_slot = Rc::clone(destroyed);
        let ticks_slot = Rc::clone(token_poll_ticks);
        let wv_for_capture = webview.clone();

        let handler = GetCookiesCompletedHandler::create(Box::new(move |status, list_opt| {
            if status.is_err() || dead_slot.get() {
                flag_slot.set(false);
                return Ok(());
            }
            let Some(list) = list_opt else {
                flag_slot.set(false);
                return Ok(());
            };

            let mut count = 0_u32;
            // SAFETY: Enumerate cookies returned by WebView2 CookieManager.
            unsafe {
                if list.Count(&mut count).is_err() {
                    flag_slot.set(false);
                    return Ok(());
                }
            }

            let mut cookie_header = String::with_capacity((count as usize).saturating_mul(32));
            for i in 0..count {
                // SAFETY: Release each COM PWSTR immediately after its call succeeds (zero leak on partial failure).
                unsafe {
                    if let Ok(cookie) = list.GetValueAtIndex(i) {
                        let mut name_raw = PWSTR(ptr::null_mut());
                        if cookie.Name(&mut name_raw).is_err() {
                            continue;
                        }
                        let name = take_pwstr(name_raw);
                        let mut val_raw = PWSTR(ptr::null_mut());
                        if cookie.Value(&mut val_raw).is_err() {
                            continue;
                        }
                        let val = take_pwstr(val_raw);
                        if !name.is_empty() {
                            if !cookie_header.is_empty() {
                                cookie_header.push_str("; ");
                            }
                            cookie_header.push_str(&name);
                            cookie_header.push('=');
                            cookie_header.push_str(&val);
                        }
                    }
                }
            }

            let captured = match target {
                LoginTarget::GoogleYtm => extract_sapisid_from_cookie(&cookie_header).is_some(),
                LoginTarget::Spotify => extract_sp_dc(&cookie_header).is_some(),
            };
            if captured {
                match target {
                    LoginTarget::Spotify => {
                        // Keep `flag_slot` set while `ExecuteScript` runs so timer/navigation ticks
                        // cannot pile up concurrent JS token polls.
                        let done_inner = Rc::clone(&done_slot);
                        let dead_inner = Rc::clone(&dead_slot);
                        let flag_inner = Rc::clone(&flag_slot);
                        let ticks_inner = Rc::clone(&ticks_slot);
                        let wv_inner = wv_for_capture.clone();
                        let exec = ExecuteScriptCompletedHandler::create(Box::new(
                            move |status, result| {
                                flag_inner.set(false);
                                if status.is_err() || dead_inner.get() {
                                    return Ok(());
                                }
                                if ferric_providers::spotify_web::parse_web_token_json(&result)
                                    .is_ok()
                                {
                                    emit_once(
                                        &done_inner,
                                        LoginPayload::SpotifySession {
                                            cookie: cookie_header.clone(),
                                            token_json: result,
                                        },
                                    );
                                    // SAFETY: Close the login window once a valid access token is captured.
                                    unsafe {
                                        let _ = PostMessageW(
                                            Some(hwnd),
                                            WM_CLOSE,
                                            WPARAM(0),
                                            LPARAM(0),
                                        );
                                    }
                                    return Ok(());
                                }
                                if !is_timer_tick {
                                    return Ok(());
                                }
                                let ticks = ticks_inner.get().saturating_add(1);
                                ticks_inner.set(ticks);
                                if ticks >= 25 {
                                    emit_once(
                                        &done_inner,
                                        LoginPayload::Failed(
                                            "Timed out waiting for Spotify access token"
                                                .to_string(),
                                        ),
                                    );
                                    // SAFETY: Close the login window after bounded token poll timeout.
                                    unsafe {
                                        let _ = PostMessageW(
                                            Some(hwnd),
                                            WM_CLOSE,
                                            WPARAM(0),
                                            LPARAM(0),
                                        );
                                    }
                                }
                                Ok(())
                            },
                        ));
                        let script = CoTaskMemPWSTR::from(SPOTIFY_TOKEN_READ_JS);
                        // SAFETY: Execute inside the signed-in page on the STA thread.
                        let exec_res =
                            unsafe { wv_inner.ExecuteScript(*script.as_ref().as_pcwstr(), &exec) };
                        if exec_res.is_err() {
                            flag_slot.set(false);
                        }
                        return Ok(());
                    }
                    LoginTarget::GoogleYtm => {
                        flag_slot.set(false);
                        emit_once(&done_slot, LoginPayload::Cookie(cookie_header));
                        if !dead_slot.get() {
                            // SAFETY: Auto-close once authenticated cookies are captured.
                            unsafe {
                                let _ = PostMessageW(Some(hwnd), WM_CLOSE, WPARAM(0), LPARAM(0));
                            }
                        }
                        return Ok(());
                    }
                }
            }
            flag_slot.set(false);
            Ok(())
        }));

        let uri = CoTaskMemPWSTR::from(target.cookie_uri());
        // SAFETY: Async cookie query for the target host on STA thread.
        unsafe {
            if cookie_manager
                .GetCookies(*uri.as_ref().as_pcwstr(), &handler)
                .is_err()
            {
                capture_in_flight.set(false);
            }
        }
    }

    unsafe fn clone_login_state(hwnd: HWND) -> Option<Rc<LoginWindowState>> {
        // SAFETY: `GWLP_USERDATA` holds `Rc::into_raw` on this STA thread until `WM_DESTROY` clears it.
        unsafe {
            let raw_ptr = GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *const LoginWindowState;
            if raw_ptr.is_null() {
                return None;
            }
            Rc::increment_strong_count(raw_ptr);
            Some(Rc::from_raw(raw_ptr))
        }
    }

    unsafe extern "system" fn login_wnd_proc(
        hwnd: HWND,
        msg: u32,
        w_param: WPARAM,
        l_param: LPARAM,
    ) -> LRESULT {
        // SAFETY: All Win32 API calls inside this system window procedure execute on the owning STA thread.
        unsafe {
            match msg {
                WM_SIZE => {
                    if let Some(state) = clone_login_state(hwnd) {
                        let mut rect = RECT::default();
                        let _ = GetClientRect(hwnd, &mut rect);
                        let _ = state.controller.SetBounds(rect);
                    }
                    LRESULT(0)
                }
                WM_TIMER => {
                    if w_param.0 == COOKIE_POLL_TIMER_ID
                        && let Some(state) = clone_login_state(hwnd)
                    {
                        if state.silent_mode {
                            let total = state.silent_total_ticks.get().saturating_add(1);
                            state.silent_total_ticks.set(total);
                            if total >= 28 {
                                emit_once(
                                    &state.done_cb,
                                    LoginPayload::Failed(
                                        "Spotify silent session refresh timed out; please sign in again"
                                            .to_string(),
                                    ),
                                );
                                let _ = PostMessageW(Some(hwnd), WM_CLOSE, WPARAM(0), LPARAM(0));
                                return LRESULT(0);
                            }
                        }
                        try_capture_ytm_cookies(
                            hwnd,
                            &state.webview,
                            &state.done_cb,
                            &state.capture_in_flight,
                            &state.destroyed,
                            &state.token_poll_ticks,
                            state.target,
                            true,
                        );
                    }
                    LRESULT(0)
                }
                WM_CLOSE => {
                    let _ = DestroyWindow(hwnd);
                    LRESULT(0)
                }
                WM_DESTROY => {
                    let _ = KillTimer(Some(hwnd), COOKIE_POLL_TIMER_ID);
                    let raw_ptr = GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *const LoginWindowState;
                    if !raw_ptr.is_null() {
                        SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                        let state = Rc::from_raw(raw_ptr);
                        state.destroyed.set(true);
                        let _ = state.controller.Close();
                        drop(state);
                    }
                    PostQuitMessage(0);
                    LRESULT(0)
                }
                _ => DefWindowProcW(hwnd, msg, w_param, l_param),
            }
        }
    }
}

#[cfg(target_os = "windows")]
pub(crate) use imp::SPOTIFY_TOKEN_HOOK_JS;

#[cfg(not(target_os = "windows"))]
mod imp {
    use super::{GoogleLoginOutcome, SpotifyLoginOutcome};
    use std::path::PathBuf;

    pub fn launch<F>(_profile_dir: PathBuf, _clear_existing_cookies: bool, on_done: F)
    where
        F: FnOnce(GoogleLoginOutcome) + Send + 'static,
    {
        on_done(GoogleLoginOutcome::Failed(
            "Native Google WebView2 sign-in is only supported on Windows.".to_string(),
        ));
    }

    pub fn launch_spotify<F>(_profile_dir: PathBuf, _clear_existing_cookies: bool, on_done: F)
    where
        F: FnOnce(SpotifyLoginOutcome) + Send + 'static,
    {
        on_done(SpotifyLoginOutcome::Failed(
            "Native Spotify WebView2 sign-in is only supported on Windows.".to_string(),
        ));
    }

    pub fn refresh_spotify_silently<F>(_profile_dir: PathBuf, _saved_sp_dc: String, on_done: F)
    where
        F: FnOnce(SpotifyLoginOutcome) + Send + 'static,
    {
        on_done(SpotifyLoginOutcome::Failed(
            "Native Spotify WebView2 silent refresh is only supported on Windows.".to_string(),
        ));
    }
}
