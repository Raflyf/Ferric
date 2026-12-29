package dev.livelydesk.ferric

import android.app.Application
import android.content.Context
import android.os.SystemClock
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import coil3.request.crossfade
import dev.livelydesk.ferric.core.CoreStateStore
import dev.livelydesk.ferric.core.NativeBridge
import okio.Path.Companion.toOkioPath
import java.io.File

/**
 * Application entry point. Registers JNI `ndk_context`, configures Coil 3 with tight mobile RAM/disk
 * budgets (20 MB memory LRU + 32 MB disk cache), trims bloaty Chromium WebView cache dirs without
 * touching login cookies, and creates [CoreStateStore] lazily.
 */
class FerricApp : Application(), SingletonImageLoader.Factory {
    lateinit var store: CoreStateStore
        private set

    @Volatile
    var initialLaunchCompleted: Boolean = false

    @Volatile
    private var lastBackgroundedElapsedMs: Long = 0L

    @Volatile
    private var trimmedWhileInBackground: Boolean = false

    @Volatile
    private var suppressResumeSplashUntilMs: Long = 0L

    private val shaderPrewarmRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    fun suppressNextResumeSplash(windowMs: Long = 180_000L) {
        suppressResumeSplashUntilMs = SystemClock.elapsedRealtime() + windowMs
    }

    fun clearPendingResumeSplash() {
        lastBackgroundedElapsedMs = 0L
        trimmedWhileInBackground = false
        suppressResumeSplashUntilMs = 0L
    }

    fun markAppBackgrounded(isChangingConfigurations: Boolean = false) {
        if (isChangingConfigurations) return
        if (lastBackgroundedElapsedMs == 0L) {
            lastBackgroundedElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    /**
     * Returns true when returning to the foreground after a long leave (`>= thresholdMs`) or after
     * Android evicted process caches under memory pressure while away (`>= 8s`), so MainActivity
     * can route smoothly through Ferric's opening animation while shaders/backdrop/Coil re-warm.
     * Suppressed automatically for in-app child launches (WebLogin, pickers, QR scanner).
     */
    fun shouldPlayResumeOpeningAnimation(thresholdMs: Long = 30_000L): Boolean {
        val stoppedAt = lastBackgroundedElapsedMs
        val trimmed = trimmedWhileInBackground
        val suppressedUntil = suppressResumeSplashUntilMs
        lastBackgroundedElapsedMs = 0L
        trimmedWhileInBackground = false
        suppressResumeSplashUntilMs = 0L
        val now = SystemClock.elapsedRealtime()
        if (suppressedUntil > now) return false
        if (stoppedAt <= 0L) return false
        val elapsedAway = (now - stoppedAt).coerceAtLeast(0L)
        return elapsedAway >= thresholdMs || (trimmed && elapsedAway >= 8_000L)
    }

    fun triggerBackgroundShaderPrewarm() {
        if (!shaderPrewarmRunning.compareAndSet(false, true)) return
        Thread(
            {
                try {
                    runCatching {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        SingletonImageLoader.get(applicationContext).diskCache
                        dev.livelydesk.ferric.ui.theme.prewarmGlassShaders()
                    }
                } finally {
                    shaderPrewarmRunning.set(false)
                }
            },
            "ferric-resume-warm",
        ).start()
    }

    override fun onCreate() {
        super.onCreate()
        NativeBridge.ensureInitialized(this)
        store = CoreStateStore(applicationContext)
        trimDisposableWebViewCachesAsync(applicationContext)
        Thread(
            {
                runCatching {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    SingletonImageLoader.get(applicationContext).diskCache
                    dev.livelydesk.ferric.ui.theme.prewarmGlassShaders()
                }
            },
            "ferric-shader-warm",
        ).start()
    }

    override fun newImageLoader(context: Context): ImageLoader =
        ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(18L * 1024L * 1024L)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("coil_artwork").toOkioPath())
                    .maxSizeBytes(36L * 1024L * 1024L)
                    .build()
            }
            .allowHardware(true)
            .crossfade(false)
            .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            runCatching {
                SingletonImageLoader.get(applicationContext).memoryCache?.clear()
            }
        }
        if (level >= TRIM_MEMORY_BACKGROUND) {
            trimmedWhileInBackground = true
            runCatching { dev.livelydesk.ferric.widget.FerricWidgetUpdater.clearCachedArt() }
            if (::store.isInitialized) {
                store.onTrimMemory()
            }
        }
    }

    private fun trimDisposableWebViewCachesAsync(ctx: Context) {
        Thread(
            {
                runCatching {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    Thread.sleep(3_000L)
                    // Prune legacy double-cached artwork_cache under cacheDir if migrated to coil_artwork.
                    pruneDirectoryIfOversized(File(ctx.cacheDir, "WebView"), maxKeepBytes = 2L * 1024L * 1024L)
                    val appWebView = ctx.getDir("webview", MODE_PRIVATE)
                    pruneDirectoryIfOversized(File(appWebView, "Default/Cache"), maxKeepBytes = 2L * 1024L * 1024L)
                    pruneDirectoryIfOversized(File(appWebView, "Default/Code Cache"), maxKeepBytes = 2L * 1024L * 1024L)
                    pruneDirectoryIfOversized(File(appWebView, "Default/GPUCache"), maxKeepBytes = 2L * 1024L * 1024L)
                    pruneDirectoryIfOversized(File(appWebView, "Default/Service Worker"), maxKeepBytes = 2L * 1024L * 1024L)
                }
            },
            "ferric-cache-hygiene",
        ).start()
    }

    private fun pruneDirectoryIfOversized(dir: File, maxKeepBytes: Long) {
        if (!dir.exists() || !dir.isDirectory) return
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        var total = files.sumOf { it.length() }
        if (total <= maxKeepBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxKeepBytes) break
            val len = f.length()
            if (f.delete()) {
                total -= len
            }
        }
    }
}
