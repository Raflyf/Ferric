package dev.livelydesk.ferric.auth

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Silent offscreen WebView refresher invoked automatically when Rust reports Spotify's
 * 1-hour web-player bearer token expired (`onSpotifyAuthExpired`), reusing the app-private
 * `CookieManager` `sp_dc` cookie so users are never repeatedly prompted to sign in.
 */
class SilentSpotifyRefresher(
    private val appContext: Context,
    private val onRefreshed: (accessToken: String, cookie: String, expiresAtMs: Long) -> Unit,
    private val onFailed: () -> Unit,
    private val fallbackSpDcProvider: () -> String? = { null },
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = AtomicBoolean(false)
    private val sessionGen = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var activeTeardown: (() -> Unit)? = null
    private val backoffLock = Any()
    private var windowStartElapsedMs = 0L
    private var attemptsInWindow = 0

    companion object {
        private const val BACKOFF_WINDOW_MS = 3 * 60 * 1000L
        private const val MAX_ATTEMPTS_PER_WINDOW = 2
        // Use a Desktop Chrome UA so open.spotify.com boots the full Web Player (emitting SSR
        // `<script id="session">` + Pathfinder Bearer tokens) instead of Android's app-upsell page.
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    fun resetBackoff() {
        synchronized(backoffLock) {
            windowStartElapsedMs = 0L
            attemptsInWindow = 0
        }
    }

    fun cancel() {
        sessionGen.incrementAndGet()
        activeTeardown?.invoke()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun triggerRefresh() {
        // Deduplicate concurrent 401 callbacks BEFORE consuming a backoff attempt so parallel
        // Home/Library/Sync failures on the 1-hour token boundary never exhaust the retry window
        // or show a false "session expired" toast while a refresh is actively running.
        if (!inFlight.compareAndSet(false, true)) return
        val gen = sessionGen.get()
        val allowed = synchronized(backoffLock) {
            val now = SystemClock.elapsedRealtime()
            if (windowStartElapsedMs == 0L || now - windowStartElapsedMs >= BACKOFF_WINDOW_MS) {
                windowStartElapsedMs = now
                attemptsInWindow = 0
            }
            if (attemptsInWindow >= MAX_ATTEMPTS_PER_WINDOW) {
                false
            } else {
                attemptsInWindow += 1
                true
            }
        }
        if (!allowed) {
            inFlight.set(false)
            onFailed()
            return
        }
        mainHandler.post {
            var wvRef: WebView? = null
            try {
                if (gen != sessionGen.get()) {
                    inFlight.set(false)
                    return@post
                }
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                var cookie = cm.getCookie(LoginHostAllowlist.SPOTIFY_ORIGIN).orEmpty()
                var spDc = LoginHostAllowlist.extractSpDc(cookie)
                if (spDc.isNullOrEmpty()) {
                    val savedRaw = fallbackSpDcProvider()?.trim().orEmpty()
                    val recovered = LoginHostAllowlist.extractSpDc(savedRaw)
                        ?: savedRaw.takeIf { it.length >= 20 && !it.contains('=') }
                    if (!recovered.isNullOrEmpty()) {
                        cm.setCookie(
                            LoginHostAllowlist.SPOTIFY_ORIGIN,
                            "sp_dc=$recovered; Domain=.spotify.com; Path=/; Secure; HttpOnly",
                        )
                        cm.flush()
                        spDc = recovered
                    }
                }
                if (spDc.isNullOrEmpty()) {
                    inFlight.set(false)
                    if (gen == sessionGen.get()) onFailed()
                    return@post
                }

                val finished = AtomicBoolean(false)
                val wv = WebView(appContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.setSupportMultipleWindows(false)
                    settings.userAgentString = DESKTOP_CHROME_UA
                    layout(0, 0, 1280, 720)
                }
                wvRef = wv
                cm.setAcceptThirdPartyCookies(wv, true)

                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        LoginHostAllowlist.SPOTIFY_TOKEN_HOOK_JS,
                        setOf(LoginHostAllowlist.SPOTIFY_ORIGIN),
                    )
                }

                lateinit var pollTask: Runnable
                lateinit var timeoutRunnable: Runnable

                val tornDown = AtomicBoolean(false)
                lateinit var teardownFn: () -> Unit
                teardownFn = {
                    finished.set(true)
                    if (tornDown.compareAndSet(false, true)) {
                        mainHandler.post {
                            if (activeTeardown === teardownFn) activeTeardown = null
                            mainHandler.removeCallbacks(pollTask)
                            mainHandler.removeCallbacks(timeoutRunnable)
                            runCatching {
                                wv.stopLoading()
                                wv.destroy()
                            }
                            inFlight.set(false)
                        }
                    }
                }
                activeTeardown = teardownFn

                timeoutRunnable = Runnable {
                    if (finished.compareAndSet(false, true)) {
                        teardownFn()
                        if (gen == sessionGen.get()) onFailed()
                    }
                }

                pollTask = object : Runnable {
                    override fun run() {
                        if (finished.get() || gen != sessionGen.get()) {
                            teardownFn()
                            return
                        }
                        try {
                            wv.evaluateJavascript(LoginHostAllowlist.SPOTIFY_TOKEN_READ_JS) { raw ->
                                if (gen != sessionGen.get()) {
                                    teardownFn()
                                    return@evaluateJavascript
                                }
                                val token = LoginHostAllowlist.parseAccessTokenFromJson(raw)
                                val expiryMs = LoginHostAllowlist.parseAccessTokenExpiryMsFromJson(raw)
                                if (token != null && finished.compareAndSet(false, true)) {
                                    val latestCookie = runCatching { cm.getCookie(LoginHostAllowlist.SPOTIFY_ORIGIN) }
                                        .getOrNull()
                                        .orEmpty()
                                    val latestSpDc = LoginHostAllowlist.extractSpDc(latestCookie) ?: spDc
                                    runCatching { cm.flush() }
                                    resetBackoff()
                                    teardownFn()
                                    if (gen == sessionGen.get() && !latestSpDc.isNullOrEmpty()) {
                                        onRefreshed(token, "sp_dc=$latestSpDc", expiryMs)
                                    } else if (gen == sessionGen.get()) {
                                        onFailed()
                                    }
                                } else if (!finished.get()) {
                                    mainHandler.postDelayed(this, 900L)
                                }
                            }
                        } catch (_: Throwable) {
                            if (finished.compareAndSet(false, true)) {
                                teardownFn()
                                if (gen == sessionGen.get()) onFailed()
                            }
                        }
                    }
                }

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val url = request?.url?.toString() ?: return true
                        return !LoginHostAllowlist.isAllowedSilentSpotifyUrl(url)
                    }

                    override fun onPageStarted(
                        view: WebView?,
                        url: String?,
                        favicon: android.graphics.Bitmap?,
                    ) {
                        if (LoginHostAllowlist.isExactOrigin(url, LoginHostAllowlist.SPOTIFY_ORIGIN)) {
                            runCatching {
                                view?.evaluateJavascript(LoginHostAllowlist.SPOTIFY_TOKEN_HOOK_JS, null)
                            }
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (LoginHostAllowlist.isExactOrigin(url, LoginHostAllowlist.SPOTIFY_ORIGIN)) {
                            runCatching {
                                view?.evaluateJavascript(LoginHostAllowlist.SPOTIFY_TOKEN_HOOK_JS, null)
                            }
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?,
                    ): Boolean {
                        if (finished.compareAndSet(false, true)) {
                            teardownFn()
                            if (gen == sessionGen.get()) onFailed()
                        }
                        return true
                    }
                }

                if (gen != sessionGen.get()) {
                    teardownFn()
                    return@post
                }
                mainHandler.postDelayed(timeoutRunnable, 25_000L)
                mainHandler.postDelayed(pollTask, 1_100L)
                wv.loadUrl("${LoginHostAllowlist.SPOTIFY_ORIGIN}/")
            } catch (_: Throwable) {
                activeTeardown = null
                runCatching {
                    wvRef?.stopLoading()
                    wvRef?.destroy()
                }
                inFlight.set(false)
                if (gen == sessionGen.get()) onFailed()
            }
        }
    }
}
