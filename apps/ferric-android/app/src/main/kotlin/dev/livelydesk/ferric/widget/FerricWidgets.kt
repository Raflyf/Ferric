package dev.livelydesk.ferric.widget

import android.app.PendingIntent
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.livelydesk.ferric.FerricApp
import dev.livelydesk.ferric.MainActivity
import dev.livelydesk.ferric.R
import dev.livelydesk.ferric.core.PlaybackProgress
import dev.livelydesk.ferric.core.PlaybackUiState
import dev.livelydesk.ferric.core.activeDisplayIsPlaying
import dev.livelydesk.ferric.core.activeDisplayTrack
import dev.livelydesk.ferric.core.runCatchingCancelSafe
import dev.livelydesk.ferric.formatDurationMs
import dev.livelydesk.ferric.playback.FerricPlaybackService
import dev.livelydesk.ferric.ui.components.streakTierFor
import dev.livelydesk.ferric.ui.theme.CoverShadeColors
import dev.livelydesk.ferric.ui.theme.CoverShadeExtractor
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val ACTION_WIDGET_PREV = "dev.livelydesk.ferric.widget.ACTION_PREV"
internal const val ACTION_WIDGET_PLAY_PAUSE = "dev.livelydesk.ferric.widget.ACTION_PLAY_PAUSE"
internal const val ACTION_WIDGET_NEXT = "dev.livelydesk.ferric.widget.ACTION_NEXT"
internal const val ACTION_WIDGET_LIKE = "dev.livelydesk.ferric.widget.ACTION_LIKE"

internal fun shouldLaunchWidgetActionViaForegroundService(action: String?): Boolean =
    action == ACTION_WIDGET_PLAY_PAUSE || action == ACTION_WIDGET_NEXT || action == ACTION_WIDGET_PREV

enum class FerricWidgetStyle(val id: String, val label: String) {
    GLASS("glass", "Glass"),
    CLEAR_GLASS("clear_glass", "Clear glass"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light"),
    COVER_COLOR("cover_color", "Cover colour"),
    ;

    companion object {
        fun fromId(raw: String?): FerricWidgetStyle =
            entries.firstOrNull { it.id == raw } ?: GLASS
    }
}

enum class WidgetCoverShape(val id: String, val label: String) {
    ROUNDED("rounded", "Rounded"),
    CIRCLE("circle", "Circle"),
    SQUARE("square", "Square"),
    ;

    companion object {
        fun fromId(raw: String?): WidgetCoverShape =
            entries.firstOrNull { it.id == raw } ?: ROUNDED
    }
}

enum class WidgetTextSize(
    val id: String,
    val label: String,
    val titleSp: Float,
    val artistSp: Float,
    val timeSp: Float,
    val coverDp: Float,
    val prevNextDp: Float,
    val playDp: Float,
    val likeDp: Float,
    val compactCoverDp: Float,
    val compactBtnDp: Float,
    val compactPlayDp: Float,
    val squareCoverDp: Float,
) {
    SMALL(
        id = "small",
        label = "Small",
        titleSp = 15f,
        artistSp = 12f,
        timeSp = 11.5f,
        coverDp = 56f,
        prevNextDp = 38f,
        playDp = 46f,
        likeDp = 36f,
        compactCoverDp = 46f,
        compactBtnDp = 34f,
        compactPlayDp = 42f,
        squareCoverDp = 44f,
    ),
    MEDIUM(
        id = "medium",
        label = "Medium",
        titleSp = 18.5f,
        artistSp = 14f,
        timeSp = 12.5f,
        coverDp = 66f,
        prevNextDp = 44f,
        playDp = 54f,
        likeDp = 42f,
        compactCoverDp = 52f,
        compactBtnDp = 38f,
        compactPlayDp = 46f,
        squareCoverDp = 52f,
    ),
    LARGE(
        id = "large",
        label = "Large",
        titleSp = 22f,
        artistSp = 16f,
        timeSp = 14f,
        coverDp = 76f,
        prevNextDp = 52f,
        playDp = 64f,
        likeDp = 48f,
        compactCoverDp = 56f,
        compactBtnDp = 42f,
        compactPlayDp = 50f,
        squareCoverDp = 60f,
    ),
    ;

    companion object {
        fun fromId(raw: String?): WidgetTextSize =
            entries.firstOrNull { it.id == raw } ?: LARGE
    }
}

enum class WidgetPlayButtonStyle(val id: String, val label: String) {
    ROUND("round", "Round"),
    PLAIN("plain", "Plain"),
    ;

    companion object {
        fun fromId(raw: String?): WidgetPlayButtonStyle =
            entries.firstOrNull { it.id == raw } ?: PLAIN
    }
}

data class FerricWidgetConfig(
    val style: FerricWidgetStyle = FerricWidgetStyle.GLASS,
    val accentSwatchIndex: Int = -1, // -1 = From cover; 0..7 = preset swatches
    val glassShine: Float = 1.0f,
    val glassThickness: Float = 0.50f,
    val cornerRoundness: Float = 0.59f,
    val frost: Float = 0.15f,
    val coverShape: WidgetCoverShape = WidgetCoverShape.ROUNDED,
    val textSize: WidgetTextSize = WidgetTextSize.LARGE,
    val playButtonStyle: WidgetPlayButtonStyle = WidgetPlayButtonStyle.PLAIN,
    val showCover: Boolean = true,
    val showProgressBar: Boolean = true,
    val showTime: Boolean = true,
    val showLikeButton: Boolean = false,
    val showPrevNext: Boolean = true,
    val showStreak: Boolean = false,
) {
    companion object {
        val ACCENT_SWATCHES = intArrayOf(
            0xFF7B61FF.toInt(), // Violet
            0xFF2979FF.toInt(), // Blue
            0xFF00BFA5.toInt(), // Teal
            0xFF22C55E.toInt(), // Green
            0xFFFFB300.toInt(), // Amber
            0xFFE86A2C.toInt(), // Ferric Orange / Coral
            0xFFEC4899.toInt(), // Pink
            0xFFEF4444.toInt(), // Red
        )
    }
}

object FerricWidgetPrefs {
    private const val PREFS_NAME = "ferric_widget_prefs"

    fun load(context: Context, appWidgetId: Int): FerricWidgetConfig {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasWidget = appWidgetId > 0 && sp.contains("w_${appWidgetId}_style")
        val p = if (hasWidget) "w_${appWidgetId}_" else "default_"
        return FerricWidgetConfig(
            style = FerricWidgetStyle.fromId(sp.getString("${p}style", null)),
            accentSwatchIndex = sp.getInt("${p}accent", -1).coerceIn(-1, FerricWidgetConfig.ACCENT_SWATCHES.lastIndex),
            glassShine = sp.getFloat("${p}shine", 1.0f).coerceIn(0f, 1f),
            glassThickness = sp.getFloat("${p}thick", 0.50f).coerceIn(0f, 1f),
            cornerRoundness = sp.getFloat("${p}corner", 0.59f).coerceIn(0f, 1f),
            frost = sp.getFloat("${p}frost", 0.15f).coerceIn(0f, 1f),
            coverShape = WidgetCoverShape.fromId(sp.getString("${p}shape", null)),
            textSize = WidgetTextSize.fromId(sp.getString("${p}text_sz", null)),
            playButtonStyle = WidgetPlayButtonStyle.fromId(sp.getString("${p}play_style", null)),
            showCover = sp.getBoolean("${p}show_cover", true),
            showProgressBar = sp.getBoolean("${p}show_prog", true),
            showTime = sp.getBoolean("${p}show_time", true),
            showLikeButton = sp.getBoolean("${p}show_like", false),
            showPrevNext = sp.getBoolean("${p}show_prev_next", true),
            showStreak = sp.getBoolean("${p}show_streak", false),
        )
    }

    fun save(context: Context, appWidgetId: Int, cfg: FerricWidgetConfig) {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || appWidgetId <= 0) return
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().apply {
            val prefix = "w_${appWidgetId}_"
            putString("${prefix}style", cfg.style.id)
            putInt("${prefix}accent", cfg.accentSwatchIndex)
            putFloat("${prefix}shine", cfg.glassShine)
            putFloat("${prefix}thick", cfg.glassThickness)
            putFloat("${prefix}corner", cfg.cornerRoundness)
            putFloat("${prefix}frost", cfg.frost)
            putString("${prefix}shape", cfg.coverShape.id)
            putString("${prefix}text_sz", cfg.textSize.id)
            putString("${prefix}play_style", cfg.playButtonStyle.id)
            putBoolean("${prefix}show_cover", cfg.showCover)
            putBoolean("${prefix}show_prog", cfg.showProgressBar)
            putBoolean("${prefix}show_time", cfg.showTime)
            putBoolean("${prefix}show_like", cfg.showLikeButton)
            putBoolean("${prefix}show_prev_next", cfg.showPrevNext)
            putBoolean("${prefix}show_streak", cfg.showStreak)
        }.apply()
    }

    fun deleteForIds(context: Context, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val keys = listOf(
            "style", "accent", "shine", "thick", "corner", "frost", "shape",
            "text_sz", "play_style", "show_cover", "show_prog", "show_time",
            "show_like", "show_prev_next", "show_streak",
        )
        sp.edit().apply {
            for (id in appWidgetIds) {
                val p = "w_${id}_"
                keys.forEach { remove("$p$it") }
            }
        }.apply()
    }

    fun saveLastKnownStreak(context: Context, days: Int) {
        if (days <= 0) return
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt("last_known_streak_days", days)
            .apply()
    }

    fun loadLastKnownStreak(context: Context): Int =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt("last_known_streak_days", 0)

    fun saveLastTrack(context: Context, track: CachedWidgetTrack) {
        if (track.title.isBlank()) return
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("last_track_id", track.trackId)
            .putString("last_track_title", track.title)
            .putString("last_track_artist", track.artist)
            .putString("last_track_album", track.album)
            .putString("last_track_thumb", track.thumbnailUrl.orEmpty())
            .putLong("last_track_dur_ms", track.durationMs)
            .putBoolean("last_track_liked", track.liked)
            .putLong("last_track_pos_ms", track.lastPositionMs)
            .apply {
                if (track.accentArgb != 0) putInt("last_track_accent_argb", track.accentArgb)
            }
            .apply()
    }

    fun loadLastTrack(context: Context): CachedWidgetTrack? {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val id = sp.getString("last_track_id", null)?.takeIf { it.isNotBlank() } ?: return null
        val title = sp.getString("last_track_title", null)?.takeIf { it.isNotBlank() } ?: return null
        val artist = sp.getString("last_track_artist", null).orEmpty()
        val album = sp.getString("last_track_album", null).orEmpty()
        val thumb = sp.getString("last_track_thumb", null)?.takeIf { it.isNotBlank() }
        val dur = sp.getLong("last_track_dur_ms", 0L).coerceAtLeast(0L)
        val liked = sp.getBoolean("last_track_liked", false)
        val pos = sp.getLong("last_track_pos_ms", 0L).coerceAtLeast(0L)
        val accent = sp.getInt("last_track_accent_argb", 0)
        return CachedWidgetTrack(
            trackId = id,
            title = title,
            artist = artist,
            album = album,
            thumbnailUrl = thumb,
            durationMs = dur,
            liked = liked,
            lastPositionMs = pos,
            accentArgb = accent,
        )
    }

    fun updateLastTrackPosition(context: Context, positionMs: Long) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong("last_track_pos_ms", positionMs.coerceAtLeast(0L))
            .apply()
    }

    fun updateLastTrackLiked(context: Context, trackId: String, liked: Boolean) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (sp.getString("last_track_id", null) == trackId) {
            sp.edit().putBoolean("last_track_liked", liked).apply()
        }
    }

    fun updateLastTrackAccent(context: Context, accentArgb: Int) {
        if (accentArgb == 0) return
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt("last_track_accent_argb", accentArgb)
            .apply()
    }

    fun saveLastCoverBitmap(context: Context, artUrl: String, bmp: Bitmap) {
        val ctx = context.applicationContext
        val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val file = File(ctx.filesDir, "widget_last_cover.png")
        if (file.exists() && sp.getString("last_cover_url", null) == artUrl) return
        runCatching {
            val tmp = File(ctx.filesDir, "widget_last_cover.png.tmp")
            FileOutputStream(tmp).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            sp.edit().putString("last_cover_url", artUrl).apply()
        }
    }

    fun loadLastCoverBitmap(context: Context, expectedUrl: String?): Bitmap? {
        val ctx = context.applicationContext
        val file = File(ctx.filesDir, "widget_last_cover.png")
        if (!file.exists()) return null
        val savedUrl = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString("last_cover_url", null)
        if (!expectedUrl.isNullOrBlank() && savedUrl != null && savedUrl != expectedUrl) {
            return null
        }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }
}

data class CachedWidgetTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val thumbnailUrl: String?,
    val durationMs: Long,
    val liked: Boolean,
    val lastPositionMs: Long,
    val accentArgb: Int,
)

class CompactStripWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onDisabled(context: Context) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
        FerricWidgetUpdater.updateAll(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, widgetId: Int, opts: Bundle) {
        FerricWidgetUpdater.updateAll(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
        FerricWidgetUpdater.clearWidgetBgCache(appWidgetIds)
        FerricWidgetPrefs.deleteForIds(context, appWidgetIds)
    }
}

class SquareCoverWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onDisabled(context: Context) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
        FerricWidgetUpdater.updateAll(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, widgetId: Int, opts: Bundle) {
        FerricWidgetUpdater.updateAll(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
        FerricWidgetUpdater.clearWidgetBgCache(appWidgetIds)
        FerricWidgetPrefs.deleteForIds(context, appWidgetIds)
    }
}

class LiquidGlassWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onDisabled(context: Context) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
        FerricWidgetUpdater.updateAll(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, widgetId: Int, opts: Bundle) {
        FerricWidgetUpdater.updateAll(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        FerricWidgetUpdater.invalidateWidgetPresenceCache()
        FerricWidgetUpdater.clearWidgetBgCache(appWidgetIds)
        FerricWidgetPrefs.deleteForIds(context, appWidgetIds)
    }
}

internal const val EXTRA_WIDGET_TOKEN = "dev.livelydesk.ferric.extra.WIDGET_TOKEN"

internal object WidgetActionAuth {
    private const val PREFS = "ferric_widget_auth"
    private const val KEY_TOKEN = "action_token_hex"

    @Volatile
    private var cachedToken: String? = null

    fun token(context: Context): String {
        cachedToken?.let { return it }
        synchronized(this) {
            cachedToken?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_TOKEN, null)?.takeIf { it.length == 32 }
            if (existing != null) {
                cachedToken = existing
                return existing
            }
            val bytes = ByteArray(16)
            java.security.SecureRandom().nextBytes(bytes)
            val hex = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(KEY_TOKEN, hex).apply()
            cachedToken = hex
            return hex
        }
    }

    fun isValid(context: Context, supplied: String?): Boolean {
        if (supplied.isNullOrBlank()) return false
        val expected = token(context)
        return java.security.MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            supplied.toByteArray(Charsets.UTF_8),
        )
    }
}

class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (shouldLaunchWidgetActionViaForegroundService(intent.action)) {
            val svcIntent = Intent(context, FerricPlaybackService::class.java).apply {
                action = intent.action
                putExtra(EXTRA_WIDGET_TOKEN, WidgetActionAuth.token(context))
            }
            if (runCatching { ContextCompat.startForegroundService(context, svcIntent) }.isSuccess) {
                return
            }
        }
        val app = context.applicationContext as? FerricApp ?: return
        val store = app.store
        val pendingResult = goAsync()
        FerricWidgetUpdater.runWidgetAction {
            try {
                withTimeoutOrNull(4_500L) {
                    when (intent.action) {
                        ACTION_WIDGET_PREV -> store.handleWidgetPrevSuspend()
                        ACTION_WIDGET_PLAY_PAUSE -> store.handleWidgetTogglePlayPauseSuspend()
                        ACTION_WIDGET_NEXT -> store.handleWidgetNextSuspend()
                        ACTION_WIDGET_LIKE -> store.handleWidgetLikeSuspend(
                            FerricWidgetPrefs.loadLastTrack(context)?.trackId,
                        )
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

object FerricWidgetRenderer {
    fun resolveAccentArgb(
        config: FerricWidgetConfig,
        coverShade: CoverShadeColors,
        artBitmap: Bitmap? = null,
        cachedAccentArgb: Int? = null,
        isLight: Boolean = config.style == FerricWidgetStyle.LIGHT,
    ): Int {
        if (config.accentSwatchIndex in FerricWidgetConfig.ACCENT_SWATCHES.indices) {
            return FerricWidgetConfig.ACCENT_SWATCHES[config.accentSwatchIndex]
        }
        val raw = artBitmap?.let { CoverShadeExtractor.extractFromBitmap(it).accent.toArgb() }
            ?: cachedAccentArgb?.takeIf { it != 0 }
            ?: coverShade.accent.toArgb()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(raw, hsl)
        if (hsl[1] < 0.08f) {
            // Pure monochrome artwork: crisp high-contrast silver/graphite tuned to widget surface
            return if (isLight) Color.rgb(44, 50, 62) else raw
        }
        hsl[2] = if (isLight) hsl[2].coerceIn(0.30f, 0.46f) else hsl[2].coerceIn(0.50f, 0.72f)
        return ColorUtils.HSLToColor(hsl)
    }

    fun renderFerricFallbackCover(
        context: Context,
        shape: WidgetCoverShape,
        accentArgb: Int,
        isLight: Boolean,
    ): Bitmap {
        val side = 144
        val bmp = createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rect = RectF(0f, 0f, side.toFloat(), side.toFloat())
        val corner = when (shape) {
            WidgetCoverShape.ROUNDED -> side * 0.22f
            WidgetCoverShape.CIRCLE -> side * 0.5f
            WidgetCoverShape.SQUARE -> side * 0.08f
        }
        val clip = Path().apply { addRoundRect(rect, corner, corner, Path.Direction.CW) }
        c.withSave {
            clipPath(clip)
            val baseStart = if (isLight) Color.rgb(240, 243, 248) else Color.rgb(26, 30, 40)
            val baseEnd = if (isLight) Color.rgb(220, 226, 236) else Color.rgb(12, 14, 20)
            c.drawRect(
                rect,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f,
                        0f,
                        side.toFloat(),
                        side.toFloat(),
                        baseStart,
                        baseEnd,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            // Soft atmospheric accent bloom + subtle copper shadow
            val accRgb = Color.argb(
                if (isLight) 42 else 74,
                Color.red(accentArgb),
                Color.green(accentArgb),
                Color.blue(accentArgb),
            )
            c.drawRect(
                rect,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        side * 0.24f,
                        side * 0.22f,
                        side * 0.92f,
                        accRgb,
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            c.drawRect(
                rect,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        side * 0.85f,
                        side * 0.88f,
                        side * 0.72f,
                        Color.argb(if (isLight) 28 else 56, 232, 106, 44),
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            // Expand past launcher safe-zone (62% inner scale) so the tilted Type-I Cassette fills ~84% cleanly
            ContextCompat.getDrawable(context.applicationContext, R.drawable.ic_launcher_foreground)?.let { fg ->
                val expand = (side * 0.16f).roundToInt()
                fg.setBounds(-expand, -expand, side + expand, side + expand)
                fg.draw(c)
            }
        }
        val strokeW = 2.2f
        val half = strokeW * 0.5f
        val rimHi = if (isLight) Color.argb(95, 255, 255, 255) else Color.argb(86, 255, 255, 255)
        val rimLo = if (isLight) Color.argb(38, 0, 0, 0) else Color.argb(26, 255, 255, 255)
        c.drawRoundRect(
            RectF(half, half, side - half, side - half),
            (corner - half).coerceAtLeast(1f),
            (corner - half).coerceAtLeast(1f),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokeW
                shader = LinearGradient(
                    0f,
                    0f,
                    side.toFloat(),
                    side.toFloat(),
                    rimHi,
                    rimLo,
                    Shader.TileMode.CLAMP,
                )
            },
        )
        return bmp
    }

    fun renderGlassBackgroundBitmap(
        widthPx: Int,
        heightPx: Int,
        config: FerricWidgetConfig,
        artBitmap: Bitmap?,
        coverShade: CoverShadeColors,
        pxPerDp: Float = 1.6f,
        wallpaperTintArgb: Int? = null,
        isCancelled: () -> Boolean = { false },
    ): Bitmap {
        val rawW = max(24, widthPx)
        val rawH = max(24, heightPx)
        val maxSide = max(rawW, rawH).toFloat()
        val downscale = min(1.0f, 640f / maxSide)
        val w = max(24, (rawW * downscale).roundToInt())
        val h = max(24, (rawH * downscale).roundToInt())
        val scale = (pxPerDp * downscale).coerceAtLeast(0.85f)

        val inset = 1.5f
        val usableMin = (min(w, h) - inset * 2f).coerceAtLeast(8f)
        val maxCorner = usableMin * 0.5f
        val cornerPx = ((4f + config.cornerRoundness.coerceIn(0f, 1f) * 36f) * scale)
            .coerceIn(min(4f * scale, maxCorner), maxCorner)
        val shine = config.glassShine.coerceIn(0f, 1f)
        val thickness = config.glassThickness.coerceIn(0f, 1f)
        val frost = config.frost.coerceIn(0f, 1f)

        if (config.style == FerricWidgetStyle.DARK || config.style == FerricWidgetStyle.LIGHT) {
            return renderSolidSurfaceBitmap(w, h, cornerPx, shine, thickness, isLight = config.style == FerricWidgetStyle.LIGHT)
        }

        val isClear = config.style == FerricWidgetStyle.CLEAR_GLASS
        var sharpPixels: IntArray? = null
        var frostedPixels: IntArray? = null

        if (!isClear) {
            val basePixels = when {
                config.style == FerricWidgetStyle.COVER_COLOR ->
                    buildAmbientScenePixels(w, h, coverShade.accent.toArgb())
                artBitmap != null ->
                    cropBitmapToIntArray(artBitmap, w, h)
                else ->
                    buildAmbientScenePixels(w, h, Color.rgb(42, 47, 58))
            }
            sharpPixels = boxBlur3Pass(basePixels, w, h, 1.2f * scale)
            frostedPixels = boxBlur3Pass(basePixels, w, h, (1.5f + frost * 12.5f) * scale)
        }

        // 1:1 optical Liquid Glass parity with in-app REFRACTION_DISPERSION_AGSL:
        // full-dome convex magnification across the entire glass body + analytical C3-continuous
        // meniscus bevel with Snell's Law refraction + pure achromatic 45° Fresnel specular rim.
        val maxBevel = usableMin * 0.46f
        val bevelWidth = ((0.14f + 0.24f * thickness) * usableMin)
            .coerceIn(min(10f * scale, maxBevel), maxBevel)
        val extrusion = (bevelWidth * (0.38f + 0.20f * thickness))
            .coerceIn(5.5f * scale, 44f * scale)
        val refractionStrength = if (isClear) {
            0f
        } else {
            ((1.05f + 1.35f * thickness) * bevelWidth)
                .coerceIn(28f * scale, 96f * scale)
        }
        val domeGain = if (isClear) 0f else (0.62f + 0.58f * thickness)

        val veils = if (isClear) {
            // Smoked achromatic crystal panel tuned 1:1 with the in-app Liquid Glass Home pill:
            // dark crystal anchor + sampled wallpaper tone + clean achromatic frost veil.
            val wp = wallpaperTintArgb ?: Color.rgb(22, 30, 44)
            val wpR = (Color.red(wp) * 0.50f + 14f).toInt().coerceIn(10, 120)
            val wpG = (Color.green(wp) * 0.50f + 16f).toInt().coerceIn(12, 124)
            val wpB = (Color.blue(wp) * 0.50f + 22f).toInt().coerceIn(16, 134)
            val smokeAlpha = (0.22f + frost * 0.30f).coerceIn(0.22f, 0.52f)
            val frostMist = (0.05f + frost * 0.14f).coerceIn(0.05f, 0.19f)
            intArrayOf(
                floatArgb(smokeAlpha, wpR, wpG, wpB),
                floatArgb(frostMist, 248, 250, 255),
            )
        } else {
            val avgLuma = averageLuma(frostedPixels)
            intArrayOf(
                floatArgb(0.08f + avgLuma.coerceIn(0f, 1f) * 0.30f, 6, 8, 12),
                floatArgb(0.04f + shine * 0.03f, 255, 255, 255),
            )
        }

        val highlightAlpha = if (isClear) shine * 0.72f + 0.24f else shine * 0.66f + 0.20f
        val highlightWidth = ((1.25f + thickness * 0.95f) * scale).coerceAtLeast(1.2f)
        val rimGain = (0.42f + 0.58f * shine) * (if (isClear) 0.92f else 0.84f)

        val outPixels = renderOpticalGlassPixels(
            frostedPixels = frostedPixels,
            sharpPixels = sharpPixels,
            w = w,
            h = h,
            inset = inset,
            scale = scale,
            radius = cornerPx,
            bevelWidth = bevelWidth,
            extrusion = extrusion,
            refractionStrength = refractionStrength,
            domeGain = domeGain,
            saturation = 1.26f,
            veils = veils,
            highlightAlpha = highlightAlpha,
            highlightWidth = highlightWidth,
            rimGain = rimGain,
            isClearGlass = isClear,
            shine = shine,
            isCancelled = isCancelled,
        )

        val out = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun renderSolidSurfaceBitmap(
        w: Int,
        h: Int,
        cornerPx: Float,
        shine: Float,
        thickness: Float,
        isLight: Boolean,
    ): Bitmap {
        val out = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val clipPath = Path().apply { addRoundRect(rect, cornerPx, cornerPx, Path.Direction.CW) }
        canvas.withSave {
            clipPath(clipPath)
            drawRect(
                rect,
                Paint().apply {
                    color = if (isLight) Color.rgb(244, 241, 248) else Color.rgb(20, 22, 26)
                },
            )
            if (shine > 0.01f) {
                val topAlpha = ((if (isLight) 140 else 44) * shine).roundToInt().coerceIn(0, 180)
                drawRect(
                    RectF(0f, 0f, w.toFloat(), h * 0.5f),
                    Paint().apply {
                        shader = LinearGradient(
                            0f,
                            0f,
                            0f,
                            h * 0.5f,
                            Color.argb(topAlpha, 255, 255, 255),
                            Color.TRANSPARENT,
                            Shader.TileMode.CLAMP,
                        )
                    },
                )
            }
        }
        val strokeW = (1.1f + thickness * 1.4f).coerceAtLeast(1f)
        val half = strokeW * 0.5f
        val hiA = (if (isLight) 96 else 110 + (shine * 70f).roundToInt()).coerceIn(32, 210)
        val loA = (if (isLight) 36 else 30 + (shine * 36f).roundToInt()).coerceIn(16, 100)
        canvas.drawRoundRect(
            RectF(half, half, w - half, h - half),
            (cornerPx - half).coerceAtLeast(1f),
            (cornerPx - half).coerceAtLeast(1f),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokeW
                shader = LinearGradient(
                    0f,
                    0f,
                    w.toFloat(),
                    h.toFloat(),
                    intArrayOf(
                        Color.argb(hiA, if (isLight) 0 else 255, if (isLight) 0 else 255, if (isLight) 0 else 255),
                        Color.argb(loA, if (isLight) 0 else 255, if (isLight) 0 else 255, if (isLight) 0 else 255),
                    ),
                    null,
                    Shader.TileMode.CLAMP,
                )
            },
        )
        return out
    }

    private fun floatArgb(alpha: Float, r: Int, g: Int, b: Int): Int {
        val a = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun cropBitmapToIntArray(src: Bitmap, outW: Int, outH: Int): IntArray {
        val srcAspect = src.width.toFloat() / max(1, src.height).toFloat()
        val dstAspect = outW.toFloat() / max(1, outH).toFloat()
        val srcRect = if (srcAspect > dstAspect) {
            val cropW = (src.height * dstAspect).roundToInt().coerceIn(1, src.width)
            val left = (src.width - cropW) / 2
            Rect(left, 0, left + cropW, src.height)
        } else {
            val cropH = (src.width / dstAspect).roundToInt().coerceIn(1, src.height)
            val top = (src.height - cropH) / 2
            Rect(0, top, src.width, top + cropH)
        }
        val scaled = createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        Canvas(scaled).drawBitmap(
            src,
            srcRect,
            RectF(0f, 0f, outW.toFloat(), outH.toFloat()),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
        val pixels = IntArray(outW * outH)
        scaled.getPixels(pixels, 0, outW, 0, 0, outW, outH)
        scaled.recycle()
        return pixels
    }

    private fun buildAmbientScenePixels(w: Int, h: Int, tintArgb: Int): IntArray {
        val baseR = Color.red(tintArgb).toFloat()
        val baseG = Color.green(tintArgb).toFloat()
        val baseB = Color.blue(tintArgb).toFloat()
        val maxSide = max(w, h).toFloat().coerceAtLeast(1f)
        val wf = w.toFloat()
        val hf = h.toFloat()
        val out = IntArray(w * h)
        var idx = 0
        for (y in 0 until h) {
            val ny = y / hf
            val shade = 1.28f - 0.62f * ny
            val rBase = baseR * shade
            val gBase = baseG * shade
            val bBase = baseB * shade
            for (x in 0 until w) {
                val nx = x / wf
                val d1 = hypot((nx - 0.18f) * wf, (ny - 0.22f) * hf)
                val w1 = (1f - d1 / (maxSide * 0.55f)).coerceIn(0f, 1f)
                val w1Sq = w1 * w1 * 0.45f
                val orbR = rBase + (255f - rBase) * w1Sq
                val orbG = gBase + (255f - gBase) * w1Sq
                val orbB = bBase + (255f - bBase) * w1Sq

                val d2 = hypot((nx - 0.85f) * wf, (ny - 0.85f) * hf)
                val w2 = (1f - d2 / (maxSide * 0.50f)).coerceIn(0f, 1f)
                val w2Sq = w2 * w2 * 0.55f
                val finR = (orbR + (baseR - orbR) * w2Sq).toInt().coerceIn(0, 255)
                val finG = (orbG + (baseG - orbG) * w2Sq).toInt().coerceIn(0, 255)
                val finB = (orbB + (baseB - orbB) * w2Sq).toInt().coerceIn(0, 255)
                out[idx++] = (0xFF shl 24) or (finR shl 16) or (finG shl 8) or finB
            }
        }
        return out
    }

    private fun boxBlur3Pass(src: IntArray, w: Int, h: Int, sigma: Float): IntArray {
        val r = (0.6f * sigma).toInt()
        if (r < 1) return src
        val n = w * h
        val rCh = FloatArray(n)
        val gCh = FloatArray(n)
        val bCh = FloatArray(n)
        for (i in 0 until n) {
            val c = src[i]
            rCh[i] = ((c ushr 16) and 0xFF).toFloat()
            gCh[i] = ((c ushr 8) and 0xFF).toFloat()
            bCh[i] = (c and 0xFF).toFloat()
        }
        val window = (r * 2 + 1).toFloat()
        val lineBuf = FloatArray(max(w, h))
        val channels = arrayOf(rCh, gCh, bCh)
        for (ch in channels) {
            repeat(3) {
                for (y in 0 until h) {
                    val row = y * w
                    var sum = 0f
                    for (k in -r..r) {
                        sum += ch[row + k.coerceIn(0, w - 1)]
                    }
                    for (x in 0 until w) {
                        lineBuf[x] = sum / window
                        val addIdx = (x + r + 1).coerceIn(0, w - 1)
                        val subIdx = (x - r).coerceIn(0, w - 1)
                        sum += ch[row + addIdx] - ch[row + subIdx]
                    }
                    System.arraycopy(lineBuf, 0, ch, row, w)
                }
                for (x in 0 until w) {
                    var sum = 0f
                    for (k in -r..r) {
                        sum += ch[k.coerceIn(0, h - 1) * w + x]
                    }
                    for (y in 0 until h) {
                        lineBuf[y] = sum / window
                        val addY = (y + r + 1).coerceIn(0, h - 1)
                        val subY = (y - r).coerceIn(0, h - 1)
                        sum += ch[addY * w + x] - ch[subY * w + x]
                    }
                    for (y in 0 until h) {
                        ch[y * w + x] = lineBuf[y]
                    }
                }
            }
        }
        val out = IntArray(n)
        for (i in 0 until n) {
            val rr = rCh[i].roundToInt().coerceIn(0, 255)
            val gg = gCh[i].roundToInt().coerceIn(0, 255)
            val bb = bCh[i].roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        return out
    }

    private fun averageLuma(pixels: IntArray?): Float {
        if (pixels == null || pixels.isEmpty()) return 0f
        var sum = 0.0
        val step = max(1, pixels.size / 1024)
        var count = 0
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i]
            val r = ((c ushr 16) and 0xFF) / 255f
            val g = ((c ushr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            sum += 0.213f * r + 0.715f * g + 0.072f * b
            count++
            i += step
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    private fun sampleBilinear(pixels: IntArray, w: Int, h: Int, sx: Float, sy: Float): Int {
        val fx = sx - 0.5f
        val fy = sy - 0.5f
        val ix = kotlin.math.floor(fx).toInt()
        val iy = kotlin.math.floor(fy).toInt()
        val tx = fx - ix
        val ty = fy - iy
        val maxX = w - 1
        val maxY = h - 1
        val x0 = ix.coerceIn(0, maxX)
        val x1 = (ix + 1).coerceIn(0, maxX)
        val y0 = iy.coerceIn(0, maxY) * w
        val y1 = (iy + 1).coerceIn(0, maxY) * w

        val c00 = pixels[y0 + x0]
        val c10 = pixels[y0 + x1]
        val c01 = pixels[y1 + x0]
        val c11 = pixels[y1 + x1]

        val itx = 1f - tx
        val ity = 1f - ty
        val r = (itx * ((c00 ushr 16) and 0xFF) + tx * ((c10 ushr 16) and 0xFF)) * ity +
            (itx * ((c01 ushr 16) and 0xFF) + tx * ((c11 ushr 16) and 0xFF)) * ty
        val g = (itx * ((c00 ushr 8) and 0xFF) + tx * ((c10 ushr 8) and 0xFF)) * ity +
            (itx * ((c01 ushr 8) and 0xFF) + tx * ((c11 ushr 8) and 0xFF)) * ty
        val b = (itx * (c00 and 0xFF) + tx * (c10 and 0xFF)) * ity +
            (itx * (c01 and 0xFF) + tx * (c11 and 0xFF)) * ty

        return (0xFF shl 24) or
            ((r + 0.5f).toInt().coerceIn(0, 255) shl 16) or
            ((g + 0.5f).toInt().coerceIn(0, 255) shl 8) or
            (b + 0.5f).toInt().coerceIn(0, 255)
    }

    private fun gradSdRoundedRect(
        px: Float,
        py: Float,
        halfW: Float,
        halfH: Float,
        cornerR: Float,
        outGrad: FloatArray,
    ) {
        val sx = if (px >= 0f) 1f else -1f
        val sy = if (py >= 0f) 1f else -1f
        val qx = abs(px) - (halfW - cornerR)
        val qy = abs(py) - (halfH - cornerR)
        if (qx > 0f && qy > 0f) {
            val len = hypot(qx, qy)
            if (len > 1e-4f) {
                outGrad[0] = (qx / len) * sx
                outGrad[1] = (qy / len) * sy
            } else {
                outGrad[0] = sx * 0.707107f
                outGrad[1] = sy * 0.707107f
            }
        } else if (qx > qy) {
            outGrad[0] = sx
            outGrad[1] = 0f
        } else {
            outGrad[0] = 0f
            outGrad[1] = sy
        }
    }

    private fun renderOpticalGlassPixels(
        frostedPixels: IntArray?,
        sharpPixels: IntArray?,
        w: Int,
        h: Int,
        inset: Float,
        scale: Float,
        radius: Float,
        bevelWidth: Float,
        extrusion: Float,
        refractionStrength: Float,
        domeGain: Float,
        saturation: Float,
        veils: IntArray,
        highlightAlpha: Float,
        highlightWidth: Float,
        rimGain: Float,
        isClearGlass: Boolean = false,
        shine: Float = 1.0f,
        isCancelled: () -> Boolean = { false },
    ): IntArray {
        val out = IntArray(w * h)
        val innerW = w.toFloat() - 2f * inset
        val innerH = h.toFloat() - 2f * inset
        if (innerW < 2f || innerH < 2f) return out

        val halfW = w.toFloat() * 0.5f
        val halfH = h.toFloat() * 0.5f
        val halfInnerW = innerW * 0.5f
        val halfInnerH = innerH * 0.5f
        val r = radius.coerceIn(0f, min(halfInnerW, halfInnerH))
        val safeBw = max(bevelWidth, 1f)
        val extrOverBw = extrusion / safeBw
        val refractionActive = frostedPixels != null && refractionStrength > 0.5f
        val sharpFadeW = safeBw * 1.15f
        val refRad = max(min(halfInnerW, halfInnerH), 16f)
        val invDomeRad = 1f / (refRad * 1.40f)
        val domeMax = min(refRad * 0.24f, 34f * scale) * domeGain
        val eta = 1f / 1.5f
        val etaSq = eta * eta
        val grad = FloatArray(2)
        val sheenScale = 0.35f + 0.65f * shine

        for (y in 0 until h) {
            if ((y and 15) == 0 && isCancelled()) {
                throw kotlinx.coroutines.CancellationException("widget optical glass render cancelled")
            }
            val yf = y.toFloat()
            val ny = (yf + 0.5f) / h.toFloat()
            val py = yf + 0.5f - halfH
            val ay = abs(py)
            val qy = ay - (halfInnerH - r)
            val row = y * w

            // Delicate achromatic curved crystal dome sheen (top catchlight + subtle lower bounce)
            val topSheen = if (ny < 0.38f) {
                val uTop = 1f - ny / 0.38f
                uTop * uTop * (if (isClearGlass) 0.20f else 0.10f) * sheenScale
            } else {
                0f
            }
            val botBounce = if (ny > 0.78f) {
                val uBot = (ny - 0.78f) / 0.22f
                uBot * uBot * (if (isClearGlass) 0.08f else 0.045f) * sheenScale
            } else {
                0f
            }
            val sheenAlpha = topSheen + botBounce

            for (x in 0 until w) {
                val xf = x.toFloat()
                val px = xf + 0.5f - halfW
                val ax = abs(px)
                val qx = ax - (halfInnerW - r)

                val d = hypot(max(qx, 0f), max(qy, 0f)) - r + min(max(qx, qy), 0f)
                val cov = (0.5f - d).coerceIn(0f, 1f)
                if (cov <= 0f) continue

                val inward = max(-d, 0f)
                val inBevel = inward < safeBw

                var nx = 0f
                var nyNorm = 0f
                var nz = 1f
                if (inBevel) {
                    gradSdRoundedRect(px, py, halfInnerW, halfInnerH, r, grad)
                    val tB = (inward / safeBw).coerceIn(0f, 1f)
                    val uB = 1f - tB
                    val mB = uB * uB * (2f - uB)
                    val dhdd = extrOverBw * mB * uB * (4f - 3f * uB) / sqrt(max(1f - mB * mB, 0.028f))
                    // gradSdRoundedRect is outward normal; gradIn = -grad -> -dhdd * gradIn = +dhdd * grad
                    val nxRaw = dhdd * grad[0]
                    val nyRaw = dhdd * grad[1]
                    val invLen = 1f / sqrt(nxRaw * nxRaw + nyRaw * nyRaw + 1f)
                    nx = nxRaw * invLen
                    nyNorm = nyRaw * invLen
                    nz = invLen
                }

                var outR = 0f
                var outG = 0f
                var outB = 0f
                var outA = 0f

                if (frostedPixels != null) {
                    // Full-dome isotropic convex magnification across the ENTIRE glass body
                    val uDomX = px * invDomeRad
                    val uDomY = py * invDomeRad
                    val domeDenom = 1f + 0.42f * (uDomX * uDomX + uDomY * uDomY)
                    var offX = -(uDomX / domeDenom) * domeMax
                    var offY = -(uDomY / domeDenom) * domeMax

                    // Snell's Law curved meniscus bevel refraction (1:1 with REFRACTION_DISPERSION_AGSL)
                    if (refractionActive && inBevel) {
                        val kSnell = 1f - etaSq * (1f - nz * nz)
                        if (kSnell > 0f) {
                            val snellF = -(eta * nz + sqrt(kSnell))
                            offX += (snellF * nx) * refractionStrength
                            offY += (snellF * nyNorm) * refractionStrength
                        }
                    }

                    val sx = (xf + 0.5f + offX).coerceIn(0.5f, w - 0.5f)
                    val sy = (yf + 0.5f + offY).coerceIn(0.5f, h - 0.5f)

                    var c = sampleBilinear(frostedPixels, w, h, sx, sy)
                    if (sharpPixels != null && refractionActive && inward < sharpFadeW) {
                        val tS = (1f - inward / sharpFadeW).coerceIn(0f, 1f)
                        val mixS = tS * tS * (3f - 2f * tS)
                        if (mixS > 0.001f) {
                            val sharpC = sampleBilinear(sharpPixels, w, h, sx, sy)
                            val invMix = 1f - mixS
                            val mr = (((c ushr 16) and 0xFF) * invMix + ((sharpC ushr 16) and 0xFF) * mixS + 0.5f).toInt().coerceIn(0, 255)
                            val mg = (((c ushr 8) and 0xFF) * invMix + ((sharpC ushr 8) and 0xFF) * mixS + 0.5f).toInt().coerceIn(0, 255)
                            val mb = ((c and 0xFF) * invMix + (sharpC and 0xFF) * mixS + 0.5f).toInt().coerceIn(0, 255)
                            c = (0xFF shl 24) or (mr shl 16) or (mg shl 8) or mb
                        }
                    }

                    val sr = ((c ushr 16) and 0xFF).toFloat()
                    val sg = ((c ushr 8) and 0xFF).toFloat()
                    val sb = (c and 0xFF).toFloat()
                    if (saturation != 1f) {
                        val luma = 0.213f * sr + 0.715f * sg + 0.072f * sb
                        outR = (luma + saturation * (sr - luma)).coerceIn(0f, 255f)
                        outG = (luma + saturation * (sg - luma)).coerceIn(0f, 255f)
                        outB = (luma + saturation * (sb - luma)).coerceIn(0f, 255f)
                    } else {
                        outR = sr
                        outG = sg
                        outB = sb
                    }
                    outA = 1f
                }

                for (veil in veils) {
                    val va = (veil ushr 24) / 255f
                    if (va > 0f) {
                        val invVa = 1f - va
                        outR = outR * invVa + ((veil ushr 16) and 0xFF) * va
                        outG = outG * invVa + ((veil ushr 8) and 0xFF) * va
                        outB = outB * invVa + (veil and 0xFF) * va
                        outA = outA * invVa + va
                    }
                }

                if (sheenAlpha > 0.001f) {
                    val invS = 1f - sheenAlpha
                    val sWhite = 255f * sheenAlpha
                    outR = outR * invS + sWhite
                    outG = outG * invS + sWhite
                    outB = outB * invS + sWhite
                    outA = outA * invS + sheenAlpha
                }

                var premulR = outR * cov
                var premulG = outG * cov
                var premulB = outB * cov
                var premulA = outA * cov

                // Pure achromatic 45° Fresnel bevel catchlight + crisp hairline crystal rim (zero RGB rainbow)
                if (inBevel) {
                    val fresnel = (1f - nz).coerceIn(0f, 1f)
                    val nxyLen = hypot(nx, nyNorm).coerceAtLeast(1e-5f)
                    val dotL = abs((nx / nxyLen) * 0.70710677f + (nyNorm / nxyLen) * 0.70710677f)
                    val dotL2 = dotL * dotL
                    val directional = dotL2 * dotL2
                    var rim = fresnel * (0.16f + 0.84f * directional) * rimGain

                    if (inward < highlightWidth + 1.2f) {
                        val hw = ((highlightWidth - inward) / (highlightWidth * 0.5f + 0.5f)).coerceIn(0f, 1f)
                        val diag = abs(grad[0] * 0.70710677f + grad[1] * 0.70710677f)
                        val dirF = 0.22f + 0.78f * diag
                        rim += highlightAlpha * dirF * hw * 0.78f
                    }
                    rim *= cov
                    if (rim > 0f) {
                        val add = rim * 255f
                        premulR += add
                        premulG += add
                        premulB += add
                        premulA += rim
                    }
                }

                val finalA = min(1f, premulA)
                if (finalA > 0f) {
                    val denom = max(finalA, 1e-4f)
                    val rInt = (min(255f, premulR) / denom).toInt().coerceIn(0, 255)
                    val gInt = (min(255f, premulG) / denom).toInt().coerceIn(0, 255)
                    val bInt = (min(255f, premulB) / denom).toInt().coerceIn(0, 255)
                    val aInt = (finalA * 255f + 0.5f).toInt().coerceIn(0, 255)
                    out[row + x] = (aInt shl 24) or (rInt shl 16) or (gInt shl 8) or bInt
                }
            }
        }
        return out
    }

    fun shapeCoverBitmap(src: Bitmap, shape: WidgetCoverShape): Bitmap {
        val side = 144
        val bmp = createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rect = RectF(0f, 0f, side.toFloat(), side.toFloat())
        val corner = when (shape) {
            WidgetCoverShape.ROUNDED -> side * 0.16f
            WidgetCoverShape.CIRCLE -> side * 0.5f
            WidgetCoverShape.SQUARE -> 4f
        }
        val clip = Path().apply { addRoundRect(rect, corner, corner, Path.Direction.CW) }
        c.withSave {
            clipPath(clip)
            drawBitmap(src, null, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
        return bmp
    }

    fun renderProgressBitmap(
        fraction: Float,
        accentArgb: Int,
        isLight: Boolean,
    ): Bitmap {
        val w = 360
        val h = 12
        val bmp = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = h * 0.5f
        val trackColor = if (isLight) Color.argb(48, 0, 0, 0) else Color.argb(88, 255, 255, 255)
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor })
        val fillW = (w * fraction.coerceIn(0f, 1f)).coerceAtLeast(if (fraction > 0.005f) h.toFloat() else 0f)
        if (fillW > 0f) {
            c.drawRoundRect(
                RectF(0f, 0f, fillW, h.toFloat()),
                r,
                r,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentArgb },
            )
        }
        return bmp
    }

    fun sampleWallpaperTint(context: Context): Int? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            WallpaperManager.getInstance(context.applicationContext)
                .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?.primaryColor
                ?.toArgb()
        } else {
            null
        }
    }.getOrNull()

    fun renderStreakBadgeBitmap(days: Int, isLight: Boolean): Bitmap {
        val safeDays = days.coerceAtLeast(0)
        val tier = streakTierFor(safeDays)
        val glowRgb = tier.glowColor.toArgb()
        val tipRgb = tier.tipColor.toArgb()
        val midRgb = tier.midColor.toArgb()
        val baseRgb = tier.baseColor.toArgb()
        val coreTopRgb = tier.coreTopColor.toArgb()
        val coreBotRgb = tier.coreBottomColor.toArgb()

        val label = "${safeDays}d"
        val h = 64
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 29f
            letterSpacing = 0.03f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val textW = textPaint.measureText(label)
        val w = (58f + textW + 24f).roundToInt().coerceAtLeast(116)
        val bmp = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rect = RectF(2f, 2f, w - 2f, h - 2f)
        val r = h * 0.5f

        val clip = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }
        c.withSave {
            clipPath(clip)
            // Smoked achromatic crystal capsule
            c.drawRect(
                rect,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f,
                        0f,
                        w.toFloat(),
                        h.toFloat(),
                        if (isLight) Color.argb(232, 34, 28, 36) else Color.argb(214, 22, 22, 28),
                        if (isLight) Color.argb(232, 18, 20, 28) else Color.argb(214, 12, 14, 20),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            // Tier-synced ember aura behind the left flame glyph
            c.drawCircle(
                29f,
                32f,
                28f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        29f,
                        32f,
                        28f,
                        ColorUtils.setAlphaComponent(glowRgb, 114),
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }

        // Specular tier-to-crystal capsule rim
        c.drawRoundRect(
            rect,
            r,
            r,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.0f
                shader = LinearGradient(
                    0f,
                    0f,
                    w.toFloat(),
                    h.toFloat(),
                    ColorUtils.setAlphaComponent(tipRgb, 175),
                    Color.argb(64, 255, 255, 255),
                    Shader.TileMode.CLAMP,
                )
            },
        )

        // Sculpted dual-tone roaring asymmetrical vector flame synced with all 6 streak tiers
        val outerFlame = Path().apply {
            moveTo(29.5f, 13f)
            cubicTo(32.5f, 20.5f, 40.5f, 25f, 40.5f, 35.5f)
            cubicTo(40.5f, 44.5f, 35f, 50f, 28f, 50f)
            cubicTo(20f, 50f, 15.5f, 43.5f, 16f, 35f)
            cubicTo(16.4f, 28.5f, 20.2f, 25.2f, 22.2f, 22.8f)
            cubicTo(22.4f, 26f, 24.4f, 27.6f, 25.4f, 25.2f)
            cubicTo(26.8f, 21.8f, 26.8f, 16.5f, 29.5f, 13f)
            close()
        }
        c.drawPath(
            outerFlame,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    28f,
                    13f,
                    28f,
                    50f,
                    intArrayOf(tipRgb, midRgb, baseRgb),
                    null,
                    Shader.TileMode.CLAMP,
                )
            },
        )

        val innerCore = Path().apply {
            moveTo(28.5f, 28f)
            cubicTo(31.5f, 32f, 34f, 36.2f, 33.4f, 41.2f)
            cubicTo(32.9f, 45.2f, 30.6f, 47.4f, 27.8f, 47.4f)
            cubicTo(24.5f, 47.4f, 22.4f, 44.6f, 22.7f, 40.5f)
            cubicTo(23f, 36.4f, 26f, 32.8f, 28.5f, 28f)
            close()
        }
        c.drawPath(
            innerCore,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    28f,
                    28f,
                    28f,
                    47.4f,
                    coreTopRgb,
                    coreBotRgb,
                    Shader.TileMode.CLAMP,
                )
            },
        )

        val fm = textPaint.fontMetrics
        val textY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f
        c.drawText(label, 52f, textY, textPaint)
        return bmp
    }

    fun renderTransportIcon(
        kind: String,
        fgArgb: Int,
        roundFillArgb: Int? = null,
    ): Bitmap {
        val s = 96
        val bmp = createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = s * 0.5f
        val cy = s * 0.5f
        if (roundFillArgb != null) {
            c.drawCircle(cx, cy, s * 0.47f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = roundFillArgb })
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fgArgb }
        when (kind) {
            "play" -> {
                val left = if (roundFillArgb != null) s * 0.36f else s * 0.24f
                val right = if (roundFillArgb != null) s * 0.76f else s * 0.84f
                val top = if (roundFillArgb != null) s * 0.24f else s * 0.17f
                val bot = if (roundFillArgb != null) s * 0.76f else s * 0.83f
                val path = Path().apply {
                    moveTo(left, top)
                    lineTo(right, cy)
                    lineTo(left, bot)
                    close()
                }
                c.drawPath(path, p)
            }
            "pause" -> {
                val barTop = if (roundFillArgb != null) s * 0.25f else s * 0.18f
                val barBot = if (roundFillArgb != null) s * 0.75f else s * 0.82f
                val rad = 8f
                c.drawRoundRect(RectF(s * 0.26f, barTop, s * 0.43f, barBot), rad, rad, p)
                c.drawRoundRect(RectF(s * 0.57f, barTop, s * 0.74f, barBot), rad, rad, p)
            }
            "next" -> {
                val t1 = Path().apply {
                    moveTo(s * 0.12f, s * 0.19f)
                    lineTo(s * 0.49f, cy)
                    lineTo(s * 0.12f, s * 0.81f)
                    close()
                }
                val t2 = Path().apply {
                    moveTo(s * 0.49f, s * 0.19f)
                    lineTo(s * 0.88f, cy)
                    lineTo(s * 0.49f, s * 0.81f)
                    close()
                }
                c.drawPath(t1, p)
                c.drawPath(t2, p)
            }
            "prev" -> {
                val t1 = Path().apply {
                    moveTo(s * 0.88f, s * 0.19f)
                    lineTo(s * 0.51f, cy)
                    lineTo(s * 0.88f, s * 0.81f)
                    close()
                }
                val t2 = Path().apply {
                    moveTo(s * 0.51f, s * 0.19f)
                    lineTo(s * 0.12f, cy)
                    lineTo(s * 0.51f, s * 0.81f)
                    close()
                }
                c.drawPath(t1, p)
                c.drawPath(t2, p)
            }
            "heart_on", "heart_off" -> {
                val hp = Path().apply {
                    moveTo(cx, s * 0.86f)
                    cubicTo(s * 0.05f, s * 0.56f, s * 0.07f, s * 0.14f, s * 0.32f, s * 0.14f)
                    cubicTo(s * 0.44f, s * 0.14f, cx, s * 0.25f, cx, s * 0.33f)
                    cubicTo(cx, s * 0.25f, s * 0.56f, s * 0.14f, s * 0.68f, s * 0.14f)
                    cubicTo(s * 0.93f, s * 0.14f, s * 0.95f, s * 0.56f, cx, s * 0.86f)
                    close()
                }
                if (kind == "heart_off") {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 9.5f
                    p.strokeJoin = Paint.Join.ROUND
                    p.strokeCap = Paint.Cap.ROUND
                }
                c.drawPath(hp, p)
            }
        }
        return bmp
    }
}

object FerricWidgetUpdater {
    private val renderDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ferric-widget-render").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val renderExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + renderDispatcher + renderExceptionHandler)
    private val updateGeneration = AtomicLong(0L)
    private val widgetApplyLock = Any()

    private data class CachedWidgetArt(
        val url: String,
        val bitmap: Bitmap,
        val accentArgb: Int,
    )

    @Volatile
    private var cachedArt: CachedWidgetArt? = null

    private val bgCache = ConcurrentHashMap<Int, Pair<String, Bitmap>>()

    // Last elapsed-time Chronometer anchor pushed to the launcher. The Chronometer ticks every
    // second inside the launcher process on its own, so we only re-anchor on real drift
    // (seek, track change, play/pause, remote handoff) and never rely on app-side timers for seconds.
    @Volatile
    private var lastChronoBaseMs: Long = Long.MIN_VALUE

    @Volatile
    private var lastChronoPlaying: Boolean = false

    @Volatile
    private var lastChronoTrackId: String? = null

    private val chronoLock = Any()

    @Volatile
    private var cachedHasWidgets: Boolean? = null

    @Volatile
    private var cachedHasWidgetsMonoMs: Long = 0L

    @Volatile
    private var cachedGlassIds: IntArray? = null

    fun invalidateWidgetPresenceCache() {
        cachedHasWidgets = null
        cachedHasWidgetsMonoMs = 0L
        cachedGlassIds = null
    }

    private fun formatWidgetClock(ms: Long): String {
        val totalSec = (ms / 1_000L).coerceAtLeast(0L)
        val hours = totalSec / 3_600L
        val mins = (totalSec % 3_600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", mins, secs)
        }
    }

    data class WidgetDisplaySnapshot(
        val trackId: String?,
        val title: String,
        val artist: String,
        val album: String,
        val thumbnailUrl: String?,
        val durationMs: Long,
        val positionMs: Long,
        val liked: Boolean,
        val isPlaying: Boolean,
        val cachedAccentArgb: Int?,
    )

    fun resolveDisplaySnapshot(
        context: Context,
        state: PlaybackUiState,
        progress: PlaybackProgress,
        persistToPrefs: Boolean = true,
        forceStopped: Boolean = false,
    ): WidgetDisplaySnapshot {
        val live = state.activeDisplayTrack()
        val diskFallback = FerricWidgetPrefs.loadLastTrack(context)

        if (live == null && diskFallback != null) {
            val durMs = diskFallback.durationMs.coerceAtLeast(0L)
            val posMs = diskFallback.lastPositionMs.coerceIn(0L, if (durMs > 0L) durMs else diskFallback.lastPositionMs.coerceAtLeast(0L))
            val liked = diskFallback.liked || state.likedTracks.any { it.id == diskFallback.trackId }
            return WidgetDisplaySnapshot(
                trackId = diskFallback.trackId,
                title = diskFallback.title,
                artist = diskFallback.artist,
                album = diskFallback.album,
                thumbnailUrl = diskFallback.thumbnailUrl,
                durationMs = durMs,
                positionMs = posMs,
                liked = liked,
                isPlaying = false,
                cachedAccentArgb = diskFallback.accentArgb.takeIf { it != 0 },
            )
        }

        val recentFallback = if (live == null) state.recentTracks.firstOrNull() else null
        val chosen = live ?: recentFallback
        if (chosen != null) {
            val isLiveTrack = live != null
            val durMs = if (isLiveTrack) {
                progress.durationMs.coerceAtLeast(chosen.durationMs.toLong()).coerceAtLeast(state.durationMs).coerceAtLeast(0L)
            } else {
                chosen.durationMs.toLong().coerceAtLeast(0L)
            }
            val posMs = if (isLiveTrack) {
                progress.positionMs.coerceIn(0L, if (durMs > 0L) durMs else progress.positionMs.coerceAtLeast(0L))
            } else if (diskFallback?.trackId == chosen.id) {
                diskFallback.lastPositionMs.coerceIn(0L, if (durMs > 0L) durMs else diskFallback.lastPositionMs.coerceAtLeast(0L))
            } else {
                0L
            }
            val playing = !forceStopped && isLiveTrack && state.activeDisplayIsPlaying()
            val title = chosen.title.ifBlank { diskFallback?.title.orEmpty() }.ifBlank { "Ready to play" }
            val artist = chosen.artist.ifBlank { diskFallback?.artist.orEmpty() }.ifBlank { "Ferric" }
            val liked = chosen.liked || state.likedTracks.any { it.id == chosen.id }
            val artSnap = cachedArt
            val accent = if (!chosen.thumbnailUrl.isNullOrBlank() && artSnap != null && chosen.thumbnailUrl == artSnap.url) {
                artSnap.accentArgb
            } else if (diskFallback?.trackId == chosen.id && diskFallback.accentArgb != 0) {
                diskFallback.accentArgb
            } else {
                null
            }
            if (persistToPrefs) {
                FerricWidgetPrefs.saveLastTrack(
                    context,
                    CachedWidgetTrack(
                        trackId = chosen.id,
                        title = title,
                        artist = artist,
                        album = chosen.album,
                        thumbnailUrl = chosen.thumbnailUrl,
                        durationMs = durMs,
                        liked = liked,
                        lastPositionMs = posMs,
                        accentArgb = accent ?: 0,
                    ),
                )
            }
            return WidgetDisplaySnapshot(
                trackId = chosen.id,
                title = title,
                artist = artist,
                album = chosen.album,
                thumbnailUrl = chosen.thumbnailUrl,
                durationMs = durMs,
                positionMs = posMs,
                liked = liked,
                isPlaying = playing,
                cachedAccentArgb = accent,
            )
        }

        if (diskFallback != null) {
            val durMs = diskFallback.durationMs.coerceAtLeast(0L)
            val posMs = diskFallback.lastPositionMs.coerceIn(0L, if (durMs > 0L) durMs else diskFallback.lastPositionMs.coerceAtLeast(0L))
            return WidgetDisplaySnapshot(
                trackId = diskFallback.trackId,
                title = diskFallback.title,
                artist = diskFallback.artist,
                album = diskFallback.album,
                thumbnailUrl = diskFallback.thumbnailUrl,
                durationMs = durMs,
                positionMs = posMs,
                liked = diskFallback.liked,
                isPlaying = false,
                cachedAccentArgb = diskFallback.accentArgb.takeIf { it != 0 },
            )
        }

        return WidgetDisplaySnapshot(
            trackId = null,
            title = "Ready to play",
            artist = "Ferric",
            album = "",
            thumbnailUrl = null,
            durationMs = 0L,
            positionMs = 0L,
            liked = false,
            isPlaying = false,
            cachedAccentArgb = null,
        )
    }

    fun runWidgetAction(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    fun clearWidgetBgCache(ids: IntArray) {
        ids.forEach { bgCache.remove(it) }
    }

    fun clearCachedArt() {
        cachedArt = null
        bgCache.clear()
    }

    fun hasAnyWidgets(context: Context): Boolean {
        val cached = cachedHasWidgets
        val now = SystemClock.elapsedRealtime()
        if (cached != null && (now - cachedHasWidgetsMonoMs) in 0L until 15_000L) {
            return cached
        }
        val manager = AppWidgetManager.getInstance(context)
        val hasAny = manager.getAppWidgetIds(ComponentName(context, LiquidGlassWidgetProvider::class.java)).isNotEmpty() ||
            manager.getAppWidgetIds(ComponentName(context, CompactStripWidgetProvider::class.java)).isNotEmpty() ||
            manager.getAppWidgetIds(ComponentName(context, SquareCoverWidgetProvider::class.java)).isNotEmpty()
        cachedHasWidgets = hasAny
        cachedHasWidgetsMonoMs = now
        return hasAny
    }

    fun updateProgressOnly(context: Context, state: PlaybackUiState, progress: PlaybackProgress) {
        val appCtx = context.applicationContext
        val gen = updateGeneration.get()
        scope.launch {
            if (gen != updateGeneration.get()) return@launch
            val manager = AppWidgetManager.getInstance(appCtx)
            val glassIds = cachedGlassIds ?: manager
                .getAppWidgetIds(ComponentName(appCtx, LiquidGlassWidgetProvider::class.java))
                .also { cachedGlassIds = it }
            val durMs = progress.durationMs
                .coerceAtLeast(state.activeDisplayTrack()?.durationMs?.toLong() ?: state.durationMs)
                .coerceAtLeast(0L)
            val posMs = progress.positionMs.coerceIn(
                0L,
                if (durMs > 0L) durMs else progress.positionMs.coerceAtLeast(0L),
            )
            if (gen != updateGeneration.get()) return@launch
            if (state.activeDisplayTrack() != null) {
                FerricWidgetPrefs.updateLastTrackPosition(appCtx, posMs)
            }
            if (glassIds.isEmpty()) return@launch

            val frac = if (durMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f
            val totalStr = formatWidgetClock(durMs)
            val snap = resolveDisplaySnapshot(appCtx, state, progress, persistToPrefs = false)
            val artSnap = cachedArt
            val memArt = if (!snap.thumbnailUrl.isNullOrBlank() && artSnap != null && snap.thumbnailUrl == artSnap.url) {
                artSnap.bitmap
            } else {
                null
            }

            val nowMono = SystemClock.elapsedRealtime()
            val expectedBase = nowMono - posMs
            val interactive = (appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != false

            synchronized(widgetApplyLock) {
                if (gen != updateGeneration.get()) return@launch
                val needChrono = synchronized(chronoLock) {
                    val changed = snap.isPlaying != lastChronoPlaying ||
                        snap.trackId != lastChronoTrackId ||
                        abs(expectedBase - lastChronoBaseMs) > 1_500L
                    if (changed) {
                        lastChronoBaseMs = expectedBase
                        lastChronoPlaying = snap.isPlaying
                        lastChronoTrackId = snap.trackId
                    }
                    changed
                }
                if (!needChrono && !interactive) return@launch

                glassIds.forEach { widgetId ->
                    if (gen != updateGeneration.get()) return@launch
                    val cfg = FerricWidgetPrefs.load(appCtx, widgetId)
                    if (!cfg.showProgressBar && !cfg.showTime) return@forEach
                    val isLight = cfg.style == FerricWidgetStyle.LIGHT
                    val accent = FerricWidgetRenderer.resolveAccentArgb(
                        cfg,
                        state.coverShade,
                        artBitmap = memArt,
                        cachedAccentArgb = snap.cachedAccentArgb ?: artSnap?.accentArgb,
                        isLight = isLight,
                    )
                    var progBmp: Bitmap? = null
                    val views = RemoteViews(appCtx.packageName, R.layout.widget_liquid_glass).apply {
                        if (cfg.showTime) {
                            if (needChrono) {
                                setChronometer(R.id.widget_time_elapsed, expectedBase, null, snap.isPlaying)
                            }
                            setTextViewText(R.id.widget_time_total, totalStr)
                        }
                        if (cfg.showProgressBar && interactive) {
                            progBmp = FerricWidgetRenderer.renderProgressBitmap(frac, accent, isLight)
                            setImageViewBitmap(R.id.widget_progress_track, progBmp)
                        }
                    }
                    try {
                        runCatching { manager.partiallyUpdateAppWidget(widgetId, views) }
                    } finally {
                        progBmp?.let { if (!it.isRecycled) it.recycle() }
                    }
                }
            }
        }
    }

    fun updateAll(
        context: Context,
        overrideState: PlaybackUiState? = null,
        persistToPrefs: Boolean = true,
        forceStopped: Boolean = false,
    ) {
        val appCtx = context.applicationContext
        val app = appCtx as? FerricApp
        val state = overrideState ?: app?.store?.uiState?.value ?: PlaybackUiState()
        val progress = app?.store?.playbackProgress?.value ?: PlaybackProgress()
        val gen = updateGeneration.incrementAndGet()

        scope.launch {
            if (gen != updateGeneration.get()) return@launch
            val manager = AppWidgetManager.getInstance(appCtx)
            val stripIds = manager.getAppWidgetIds(ComponentName(appCtx, CompactStripWidgetProvider::class.java))
            val squareIds = manager.getAppWidgetIds(ComponentName(appCtx, SquareCoverWidgetProvider::class.java))
            val glassIds = manager.getAppWidgetIds(ComponentName(appCtx, LiquidGlassWidgetProvider::class.java))
            cachedGlassIds = glassIds
            val noWidgets = stripIds.isEmpty() && squareIds.isEmpty() && glassIds.isEmpty()
            cachedHasWidgets = !noWidgets
            cachedHasWidgetsMonoMs = SystemClock.elapsedRealtime()
            if (noWidgets && !persistToPrefs) return@launch

            val snap = resolveDisplaySnapshot(
                appCtx,
                state,
                progress,
                persistToPrefs = persistToPrefs,
                forceStopped = forceStopped,
            )
            if (noWidgets) return@launch

            val artUrl = snap.thumbnailUrl
            val resolvedArt = resolveCachedCoverArt(appCtx, artUrl)
            val cachedBmp = resolvedArt?.bitmap
            applyWidgets(
                appCtx,
                manager,
                state,
                snap.copy(cachedAccentArgb = snap.cachedAccentArgb ?: resolvedArt?.accentArgb),
                cachedBmp,
                stripIds,
                squareIds,
                glassIds,
                gen = gen,
                allowColdBgRender = true,
            )

            if (!forceStopped && !artUrl.isNullOrBlank() && (cachedArt?.url != artUrl || cachedBmp == null) && gen == updateGeneration.get()) {
                val bmp = runCatchingCancelSafe {
                    val loader = SingletonImageLoader.get(appCtx)
                    val req = ImageRequest.Builder(appCtx)
                        .data(dev.livelydesk.ferric.util.ArtworkUrls.forTarget(artUrl, 512))
                        .size(512, 512)
                        .allowHardware(false)
                        .build()
                    val result = loader.execute(req)
                    (result as? SuccessResult)?.image?.toBitmap()
                }.getOrNull()
                if (bmp != null) {
                    val extracted = CoverShadeExtractor.extractFromBitmap(bmp).accent.toArgb()
                    cachedArt = CachedWidgetArt(artUrl, bmp, extracted)
                    FerricWidgetPrefs.saveLastCoverBitmap(appCtx, artUrl, bmp)
                    FerricWidgetPrefs.updateLastTrackAccent(appCtx, extracted)
                    val latest = overrideState ?: app?.store?.uiState?.value ?: state
                    val latestProg = app?.store?.playbackProgress?.value ?: progress
                    val latestSnap = resolveDisplaySnapshot(
                        appCtx,
                        latest,
                        latestProg,
                        persistToPrefs = persistToPrefs,
                        forceStopped = forceStopped,
                    )
                    if (gen == updateGeneration.get() && latestSnap.thumbnailUrl == artUrl) {
                        applyWidgets(
                            appCtx,
                            manager,
                            latest,
                            latestSnap.copy(cachedAccentArgb = extracted),
                            bmp,
                            stripIds,
                            squareIds,
                            glassIds,
                            gen = gen,
                            allowColdBgRender = true,
                        )
                    }
                }
            }
        }
    }

    fun updateAllSync(
        context: Context,
        overrideState: PlaybackUiState,
        overrideProgress: PlaybackProgress? = null,
        persistToPrefs: Boolean = true,
        forceStopped: Boolean = true,
    ) {
        val appCtx = context.applicationContext
        val app = appCtx as? FerricApp
        val progress = overrideProgress ?: app?.store?.playbackProgress?.value ?: PlaybackProgress()
        val gen = updateGeneration.incrementAndGet()
        val isMainThread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val manager = AppWidgetManager.getInstance(appCtx)
        val stripIds = manager.getAppWidgetIds(ComponentName(appCtx, CompactStripWidgetProvider::class.java))
        val squareIds = manager.getAppWidgetIds(ComponentName(appCtx, SquareCoverWidgetProvider::class.java))
        val glassIds = manager.getAppWidgetIds(ComponentName(appCtx, LiquidGlassWidgetProvider::class.java))
        cachedGlassIds = glassIds
        val noWidgets = stripIds.isEmpty() && squareIds.isEmpty() && glassIds.isEmpty()
        cachedHasWidgets = !noWidgets
        cachedHasWidgetsMonoMs = SystemClock.elapsedRealtime()
        if (noWidgets && !persistToPrefs) return

        val snap = resolveDisplaySnapshot(
            appCtx,
            overrideState,
            progress,
            persistToPrefs = persistToPrefs,
            forceStopped = forceStopped,
        )
        if (noWidgets) return

        val resolvedArt = resolveCachedCoverArt(appCtx, snap.thumbnailUrl)
        applyWidgets(
            appCtx,
            manager,
            overrideState,
            snap.copy(cachedAccentArgb = snap.cachedAccentArgb ?: resolvedArt?.accentArgb),
            resolvedArt?.bitmap,
            stripIds,
            squareIds,
            glassIds,
            gen = gen,
            allowColdBgRender = !isMainThread,
        )
    }

    private fun resolveCachedCoverArt(appCtx: Context, artUrl: String?): CachedWidgetArt? {
        val existing = cachedArt
        if (!artUrl.isNullOrBlank() && existing != null && existing.url == artUrl && !existing.bitmap.isRecycled) {
            return existing
        }
        val diskBmp = FerricWidgetPrefs.loadLastCoverBitmap(appCtx, artUrl) ?: return null
        val extracted = CoverShadeExtractor.extractFromBitmap(diskBmp).accent.toArgb()
        val entry = CachedWidgetArt(artUrl.orEmpty(), diskBmp, extracted)
        if (!artUrl.isNullOrBlank()) {
            cachedArt = entry
            FerricWidgetPrefs.updateLastTrackAccent(appCtx, extracted)
        }
        return entry
    }

    private fun applyWidgets(
        context: Context,
        manager: AppWidgetManager,
        state: PlaybackUiState,
        snap: WidgetDisplaySnapshot,
        artBitmap: Bitmap?,
        stripIds: IntArray,
        squareIds: IntArray,
        glassIds: IntArray,
        gen: Long,
        allowColdBgRender: Boolean,
    ) {
        val activePlaying = snap.isPlaying
        val title = snap.title
        val artist = snap.artist
        val durMs = snap.durationMs
        val posMs = snap.positionMs
        val frac = if (durMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f
        val elapsedStr = formatDurationMs(posMs)
        val totalStr = formatDurationMs(durMs)
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val statsDays = state.listeningStats?.currentStreakDays?.toInt() ?: 0
        if (statsDays > 0) {
            FerricWidgetPrefs.saveLastKnownStreak(context, statsDays)
        }
        val streakDays = if (statsDays > 0) statsDays else FerricWidgetPrefs.loadLastKnownStreak(context)
        val wallpaperTint = FerricWidgetRenderer.sampleWallpaperTint(context)

        val openAppIntent = PendingIntent.getActivity(
            context,
            100,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun actionPi(reqCode: Int, action: String): PendingIntent {
            if (shouldLaunchWidgetActionViaForegroundService(action)) {
                val svcIntent = Intent(context, FerricPlaybackService::class.java).apply {
                    this.action = action
                    putExtra(EXTRA_WIDGET_TOKEN, WidgetActionAuth.token(context))
                }
                return PendingIntent.getForegroundService(
                    context,
                    reqCode,
                    svcIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            return PendingIntent.getBroadcast(
                context,
                reqCode,
                Intent(context, WidgetActionReceiver::class.java).apply { this.action = action },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun measureTargetPx(widgetId: Int, defaultWdp: Int, defaultHdp: Int): Triple<Int, Int, Float> {
            val opts = manager.getAppWidgetOptions(widgetId)
            val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            val maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val wDp = (if (maxW > 0) maxW else if (minW > 0) minW else defaultWdp).coerceAtLeast(48)
            val hDp = (if (minH > 0) minH else defaultHdp).coerceAtLeast(48)
            return computeSafeWidgetBgDimensions(
                wDp = wDp,
                hDp = hDp,
                density = density,
                displayWidthPx = metrics.widthPixels,
                displayHeightPx = metrics.heightPixels,
            )
        }

        fun applySquareDpSize(views: RemoteViews, viewId: Int, dp: Float) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                WidgetApi31Bridge.setSquareDpSize(views, viewId, dp)
            }
        }

        fun bindThemedCommon(
            views: RemoteViews,
            widgetId: Int,
            defWdp: Int,
            defHdp: Int,
            coverDpForSize: (WidgetTextSize) -> Float,
            btnDpForSize: (WidgetTextSize) -> Float,
            playDpForSize: (WidgetTextSize) -> Float,
            hasProgressViews: Boolean,
            ephemeral: MutableList<Bitmap>,
        ): Boolean {
            val cfg = FerricWidgetPrefs.load(context, widgetId)
            val isLight = cfg.style == FerricWidgetStyle.LIGHT
            val fgPrimary = if (isLight) Color.rgb(20, 22, 28) else Color.WHITE
            val fgSecondary = if (isLight) Color.argb(185, 36, 40, 50) else Color.argb(215, 255, 255, 255)
            val accent = FerricWidgetRenderer.resolveAccentArgb(
                cfg,
                state.coverShade,
                artBitmap = artBitmap,
                cachedAccentArgb = snap.cachedAccentArgb,
                isLight = isLight,
            )

            val (wPx, hPx, pxPerDp) = measureTargetPx(widgetId, defWdp, defHdp)
            val bgKey = buildString(96) {
                append(wPx).append('x').append(hPx).append('|')
                append(cfg.style.name).append('|')
                append((cfg.glassShine * 100f).roundToInt()).append('|')
                append((cfg.glassThickness * 100f).roundToInt()).append('|')
                append((cfg.cornerRoundness * 100f).roundToInt()).append('|')
                append((cfg.frost * 100f).roundToInt()).append('|')
                if (artBitmap != null) append(snap.thumbnailUrl.orEmpty())
                append('|').append(state.coverShade.accent.toArgb())
                append('|').append(wallpaperTint ?: 0)
            }
            val cachedBg = bgCache[widgetId]?.takeIf { it.first == bgKey && !it.second.isRecycled }?.second
            val fullUpdate = cachedBg != null || allowColdBgRender
            if (fullUpdate) {
                val bgBmp = cachedBg ?: runCatching {
                    FerricWidgetRenderer.renderGlassBackgroundBitmap(
                        wPx,
                        hPx,
                        cfg,
                        artBitmap,
                        state.coverShade,
                        pxPerDp,
                        wallpaperTint,
                    )
                }.getOrNull()?.also { fresh ->
                    bgCache[widgetId] = bgKey to fresh
                }
                if (bgBmp != null) {
                    views.setImageViewBitmap(R.id.widget_glass_bg, bgBmp)
                }
            }

            val artDp = coverDpForSize(cfg.textSize)
            val btnDp = btnDpForSize(cfg.textSize)
            val playDp = playDpForSize(cfg.textSize)
            applySquareDpSize(views, R.id.widget_art, artDp)
            applySquareDpSize(views, R.id.widget_btn_play, playDp)

            val compactTextScale = if (!hasProgressViews && defHdp <= 96) 0.84f else if (!hasProgressViews) 0.88f else 1.0f
            views.setTextViewText(R.id.widget_title, title)
            views.setTextViewText(R.id.widget_artist, artist)
            views.setTextColor(R.id.widget_title, fgPrimary)
            views.setTextColor(R.id.widget_artist, fgSecondary)
            views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, cfg.textSize.titleSp * compactTextScale)
            views.setTextViewTextSize(R.id.widget_artist, TypedValue.COMPLEX_UNIT_SP, cfg.textSize.artistSp * compactTextScale)

            if (cfg.showCover) {
                views.setViewVisibility(R.id.widget_art, View.VISIBLE)
                val coverBmp = if (artBitmap != null) {
                    FerricWidgetRenderer.shapeCoverBitmap(artBitmap, cfg.coverShape)
                } else {
                    FerricWidgetRenderer.renderFerricFallbackCover(context, cfg.coverShape, accent, isLight)
                }.also { ephemeral.add(it) }
                views.setImageViewBitmap(R.id.widget_art, coverBmp)
            } else {
                views.setViewVisibility(R.id.widget_art, View.GONE)
            }

            val playKind = if (activePlaying) "pause" else "play"
            val playBmp = if (cfg.playButtonStyle == WidgetPlayButtonStyle.ROUND) {
                val iconTint = if (isLight) Color.WHITE else Color.rgb(16, 18, 24)
                FerricWidgetRenderer.renderTransportIcon(playKind, iconTint, accent)
            } else {
                FerricWidgetRenderer.renderTransportIcon(playKind, fgPrimary, null)
            }.also { ephemeral.add(it) }
            views.setImageViewBitmap(R.id.widget_btn_play, playBmp)

            if (hasProgressViews) {
                val showStreakPill = cfg.showStreak && streakDays > 0
                views.setViewVisibility(R.id.widget_streak_badge, if (showStreakPill) View.VISIBLE else View.GONE)
                if (showStreakPill) {
                    val streakBmp = FerricWidgetRenderer.renderStreakBadgeBitmap(streakDays, isLight)
                        .also { ephemeral.add(it) }
                    views.setImageViewBitmap(R.id.widget_streak_badge, streakBmp)
                }

                applySquareDpSize(views, R.id.widget_btn_prev, btnDp)
                applySquareDpSize(views, R.id.widget_btn_next, btnDp)
                applySquareDpSize(views, R.id.widget_btn_like, cfg.textSize.likeDp)

                views.setViewVisibility(R.id.widget_btn_like, if (cfg.showLikeButton) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.widget_transport_like_gap, if (cfg.showLikeButton) View.VISIBLE else View.GONE)
                val useSideSpacers = !(cfg.showLikeButton && cfg.showPrevNext)
                views.setViewVisibility(R.id.widget_transport_lead_spacer, if (useSideSpacers) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.widget_transport_trail_spacer, if (useSideSpacers) View.VISIBLE else View.GONE)

                if (cfg.showLikeButton) {
                    val liked = snap.liked
                    val likeColor = if (liked) accent else fgPrimary
                    val likeBmp = FerricWidgetRenderer.renderTransportIcon(if (liked) "heart_on" else "heart_off", likeColor)
                        .also { ephemeral.add(it) }
                    views.setImageViewBitmap(R.id.widget_btn_like, likeBmp)
                }

                val prevNextVis = if (cfg.showPrevNext) View.VISIBLE else View.GONE
                views.setViewVisibility(R.id.widget_btn_prev, prevNextVis)
                views.setViewVisibility(R.id.widget_btn_next, prevNextVis)
                views.setViewVisibility(R.id.widget_transport_gap_left, prevNextVis)
                views.setViewVisibility(R.id.widget_transport_gap_right, prevNextVis)
                if (cfg.showPrevNext) {
                    val prevBmp = FerricWidgetRenderer.renderTransportIcon("prev", fgPrimary).also { ephemeral.add(it) }
                    val nextBmp = FerricWidgetRenderer.renderTransportIcon("next", fgPrimary).also { ephemeral.add(it) }
                    views.setImageViewBitmap(R.id.widget_btn_prev, prevBmp)
                    views.setImageViewBitmap(R.id.widget_btn_next, nextBmp)
                }

                val showBottomRow = cfg.showProgressBar || cfg.showTime
                views.setViewVisibility(R.id.widget_progress_row, if (showBottomRow) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.widget_time_elapsed, if (cfg.showTime) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.widget_time_total, if (cfg.showTime) View.VISIBLE else View.GONE)
                views.setViewVisibility(
                    R.id.widget_progress_track,
                    when {
                        cfg.showProgressBar -> View.VISIBLE
                        cfg.showTime -> View.INVISIBLE
                        else -> View.GONE
                    },
                )
                if (cfg.showTime) {
                    val chronoBase = android.os.SystemClock.elapsedRealtime() - posMs
                    views.setChronometer(R.id.widget_time_elapsed, chronoBase, null, activePlaying)
                    synchronized(chronoLock) {
                        lastChronoBaseMs = chronoBase
                        lastChronoPlaying = activePlaying
                        lastChronoTrackId = snap.trackId
                    }
                    views.setTextViewText(R.id.widget_time_total, formatWidgetClock(durMs))
                    views.setTextColor(R.id.widget_time_elapsed, fgSecondary)
                    views.setTextColor(R.id.widget_time_total, fgSecondary)
                    views.setTextViewTextSize(R.id.widget_time_elapsed, TypedValue.COMPLEX_UNIT_SP, cfg.textSize.timeSp)
                    views.setTextViewTextSize(R.id.widget_time_total, TypedValue.COMPLEX_UNIT_SP, cfg.textSize.timeSp)
                }
                if (cfg.showProgressBar) {
                    val progBmp = FerricWidgetRenderer.renderProgressBitmap(frac, accent, isLight)
                        .also { ephemeral.add(it) }
                    views.setImageViewBitmap(R.id.widget_progress_track, progBmp)
                }
            }
            return fullUpdate
        }

        fun commitWidgetViews(
            widgetId: Int,
            layoutResId: Int,
            views: RemoteViews,
            fullUpdate: Boolean,
        ) {
            synchronized(widgetApplyLock) {
                if (gen != updateGeneration.get()) return
                if (fullUpdate) {
                    updateAppWidgetSafe(
                        context = context,
                        manager = manager,
                        widgetId = widgetId,
                        layoutResId = layoutResId,
                        views = views,
                        title = title,
                        artist = artist,
                        openAppIntent = openAppIntent,
                    )
                } else {
                    // Main-thread teardown after TRIM_MEMORY cleared bgCache: apply partial update
                    // (play icon, stopped Chronometer, text, progress) without blocking Main thread
                    // on CPU glass rendering and without wiping the launcher's existing glass bitmap.
                    runCatching { manager.partiallyUpdateAppWidget(widgetId, views) }
                }
            }
        }

        stripIds.forEach { widgetId ->
            if (gen != updateGeneration.get()) return
            val cfg = FerricWidgetPrefs.load(context, widgetId)
            val isLight = cfg.style == FerricWidgetStyle.LIGHT
            val fgPrimary = if (isLight) Color.rgb(20, 22, 28) else Color.WHITE
            val ephemeral = ArrayList<Bitmap>(6)
            try {
                var fullUpdate = true
                val views = RemoteViews(context.packageName, R.layout.widget_compact_strip).apply {
                    fullUpdate = bindThemedCommon(
                        this,
                        widgetId,
                        320,
                        76,
                        coverDpForSize = { it.compactCoverDp },
                        btnDpForSize = { it.compactBtnDp },
                        playDpForSize = { it.compactPlayDp },
                        hasProgressViews = false,
                        ephemeral = ephemeral,
                    )
                    applySquareDpSize(this, R.id.widget_btn_prev, cfg.textSize.compactBtnDp)
                    applySquareDpSize(this, R.id.widget_btn_next, cfg.textSize.compactBtnDp)
                    val prevNextVis = if (cfg.showPrevNext) View.VISIBLE else View.GONE
                    setViewVisibility(R.id.widget_btn_prev, prevNextVis)
                    setViewVisibility(R.id.widget_btn_next, prevNextVis)
                    if (cfg.showPrevNext) {
                        val prevBmp = FerricWidgetRenderer.renderTransportIcon("prev", fgPrimary).also { ephemeral.add(it) }
                        val nextBmp = FerricWidgetRenderer.renderTransportIcon("next", fgPrimary).also { ephemeral.add(it) }
                        setImageViewBitmap(R.id.widget_btn_prev, prevBmp)
                        setImageViewBitmap(R.id.widget_btn_next, nextBmp)
                    }
                    setOnClickPendingIntent(R.id.widget_root, openAppIntent)
                    setOnClickPendingIntent(R.id.widget_btn_prev, actionPi(101, ACTION_WIDGET_PREV))
                    setOnClickPendingIntent(R.id.widget_btn_play, actionPi(102, ACTION_WIDGET_PLAY_PAUSE))
                    setOnClickPendingIntent(R.id.widget_btn_next, actionPi(103, ACTION_WIDGET_NEXT))
                }
                commitWidgetViews(widgetId, R.layout.widget_compact_strip, views, fullUpdate)
            } finally {
                ephemeral.forEach { if (!it.isRecycled) it.recycle() }
            }
        }

        squareIds.forEach { widgetId ->
            if (gen != updateGeneration.get()) return
            val cfg = FerricWidgetPrefs.load(context, widgetId)
            val isLight = cfg.style == FerricWidgetStyle.LIGHT
            val fgPrimary = if (isLight) Color.rgb(20, 22, 28) else Color.WHITE
            val accent = FerricWidgetRenderer.resolveAccentArgb(
                cfg,
                state.coverShade,
                artBitmap = artBitmap,
                cachedAccentArgb = snap.cachedAccentArgb,
                isLight = isLight,
            )
            val liked = snap.liked
            val ephemeral = ArrayList<Bitmap>(6)
            try {
                var fullUpdate = true
                val views = RemoteViews(context.packageName, R.layout.widget_square_cover).apply {
                    fullUpdate = bindThemedCommon(
                        this,
                        widgetId,
                        180,
                        180,
                        coverDpForSize = { it.squareCoverDp },
                        btnDpForSize = { it.compactBtnDp },
                        playDpForSize = { it.compactPlayDp },
                        hasProgressViews = false,
                        ephemeral = ephemeral,
                    )
                    applySquareDpSize(this, R.id.widget_btn_next, cfg.textSize.compactBtnDp)
                    applySquareDpSize(this, R.id.widget_btn_like, cfg.textSize.compactBtnDp)
                    setViewVisibility(R.id.widget_btn_next, if (cfg.showPrevNext) View.VISIBLE else View.GONE)
                    if (cfg.showPrevNext) {
                        val nextBmp = FerricWidgetRenderer.renderTransportIcon("next", fgPrimary).also { ephemeral.add(it) }
                        setImageViewBitmap(R.id.widget_btn_next, nextBmp)
                    }
                    setViewVisibility(R.id.widget_btn_like, if (cfg.showLikeButton) View.VISIBLE else View.GONE)
                    if (cfg.showLikeButton) {
                        val likeBmp = FerricWidgetRenderer.renderTransportIcon(
                            if (liked) "heart_on" else "heart_off",
                            if (liked) accent else fgPrimary,
                        ).also { ephemeral.add(it) }
                        setImageViewBitmap(R.id.widget_btn_like, likeBmp)
                    }
                    setOnClickPendingIntent(R.id.widget_root, openAppIntent)
                    setOnClickPendingIntent(R.id.widget_btn_play, actionPi(202, ACTION_WIDGET_PLAY_PAUSE))
                    setOnClickPendingIntent(R.id.widget_btn_next, actionPi(203, ACTION_WIDGET_NEXT))
                    setOnClickPendingIntent(R.id.widget_btn_like, actionPi(204, ACTION_WIDGET_LIKE))
                }
                commitWidgetViews(widgetId, R.layout.widget_square_cover, views, fullUpdate)
            } finally {
                ephemeral.forEach { if (!it.isRecycled) it.recycle() }
            }
        }

        glassIds.forEach { widgetId ->
            if (gen != updateGeneration.get()) return
            val ephemeral = ArrayList<Bitmap>(8)
            try {
                var fullUpdate = true
                val views = RemoteViews(context.packageName, R.layout.widget_liquid_glass).apply {
                    fullUpdate = bindThemedCommon(
                        this,
                        widgetId,
                        340,
                        175,
                        coverDpForSize = { it.coverDp },
                        btnDpForSize = { it.prevNextDp },
                        playDpForSize = { it.playDp },
                        hasProgressViews = true,
                        ephemeral = ephemeral,
                    )
                    setOnClickPendingIntent(R.id.widget_root, openAppIntent)
                    setOnClickPendingIntent(R.id.widget_btn_prev, actionPi(301, ACTION_WIDGET_PREV))
                    setOnClickPendingIntent(R.id.widget_btn_play, actionPi(302, ACTION_WIDGET_PLAY_PAUSE))
                    setOnClickPendingIntent(R.id.widget_btn_next, actionPi(303, ACTION_WIDGET_NEXT))
                    setOnClickPendingIntent(R.id.widget_btn_like, actionPi(304, ACTION_WIDGET_LIKE))
                }
                commitWidgetViews(widgetId, R.layout.widget_liquid_glass, views, fullUpdate)
            } finally {
                ephemeral.forEach { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun updateAppWidgetSafe(
        context: Context,
        manager: AppWidgetManager,
        widgetId: Int,
        layoutResId: Int,
        views: RemoteViews,
        title: String,
        artist: String,
        openAppIntent: PendingIntent,
    ) {
        val posted = runCatching { manager.updateAppWidget(widgetId, views) }.isSuccess
        if (!posted) {
            // SystemServer enforces a strict 6 * screenW * screenH bitmap byte cap on RemoteViews;
            // fall back cleanly to a bitmap-free text update if a low-RAM launcher rejects bitmaps.
            runCatching {
                val minimal = RemoteViews(context.packageName, layoutResId).apply {
                    setTextViewText(R.id.widget_title, title)
                    setTextViewText(R.id.widget_artist, artist)
                    setOnClickPendingIntent(R.id.widget_root, openAppIntent)
                }
                manager.updateAppWidget(widgetId, minimal)
            }
        }
    }
}

internal fun computeSafeWidgetBgDimensions(
    wDp: Int,
    hDp: Int,
    density: Float,
    displayWidthPx: Int,
    displayHeightPx: Int,
): Triple<Int, Int, Float> {
    val safeWDp = wDp.coerceAtLeast(48)
    val safeHDp = hDp.coerceAtLeast(48)
    val scale = min(density, 2.0f).coerceAtLeast(1.35f)
    var wPx = (safeWDp * scale).roundToInt().coerceIn(220, 560)
    var hPx = (safeHDp * scale).roundToInt().coerceIn(100, 320)
    val maxTotalBytes = (displayWidthPx.toLong() * displayHeightPx.toLong() * 6L).coerceAtLeast(1_500_000L)
    val bgBudgetBytes = min(maxTotalBytes / 4L, 720_000L)
    val curBytes = wPx.toLong() * hPx.toLong() * 4L
    if (curBytes > bgBudgetBytes && curBytes > 0L) {
        val ratio = sqrt(bgBudgetBytes.toDouble() / curBytes.toDouble()).toFloat()
        wPx = (wPx * ratio).roundToInt().coerceAtLeast(120)
        hPx = (hPx * ratio).roundToInt().coerceAtLeast(64)
    }
    return Triple(
        wPx,
        hPx,
        min(wPx.toFloat() / safeWDp.toFloat(), hPx.toFloat() / safeHDp.toFloat()),
    )
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
private object WidgetApi31Bridge {
    @androidx.annotation.DoNotInline
    fun setSquareDpSize(views: RemoteViews, viewId: Int, dp: Float) {
        views.setViewLayoutWidth(viewId, dp, TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutHeight(viewId, dp, TypedValue.COMPLEX_UNIT_DIP)
    }
}
