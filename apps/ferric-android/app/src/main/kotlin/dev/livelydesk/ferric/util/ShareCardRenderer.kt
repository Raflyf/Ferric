package dev.livelydesk.ferric.util

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.graphics.withSave
import dev.livelydesk.ferric.core.runCatchingCancelSafe
import androidx.core.graphics.withTranslation
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.livelydesk.ferric.R
import dev.livelydesk.ferric.ui.theme.CoverShadeColors
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.ferric_mobile_ffi.FfiTrack

enum class ShareCardAspect(val label: String, val widthPx: Int, val heightPx: Int) {
    STORY_9_16("9:16 Story", 1080, 1920),
    SQUARE_1_1("1:1 Square", 1080, 1080),
}

enum class ShareCardStyle(val label: String) {
    LIQUID_GLASS("Liquid Glass"),
    FROSTED("Frosted"),
    ADAPTIVE_GRADIENT("Editorial"),
    AMOLED("AMOLED"),
}

enum class ShareVideoLayout(val label: String) {
    LYRIC_CARD("Lyric Card"),
    PLAYER_LYRICS("Player + Lyrics"),
}

enum class CollageCardVariant(val label: String) {
    WIDGET_PLAYER("Player"),
    LYRIC_CARD("Lyrics"),
    VINYL_DISC("Vinyl"),
    MINI_PILL("Compact"),
}

enum class PosterParticleEffect(val label: String) {
    NONE("Clean"),
    STARDUST("Gallery Mat"),
    FILM_GRAIN("35mm Film"),
    LIGHT_LEAKS("Halation"),
    PRISM_SHARDS("Caustics"),
    NEON_BEAMS("Anamorphic"),
    AURORA_BOKEH("Pro-Mist"),
    HEARTS("Vinyl Press"),
    EMBERS("Instant"),
    CONFETTI("Swiss Grid"),
}

data class ShareCollageItem(
    val id: String,
    val track: FfiTrack,
    val lyricExcerpt: String = "",
    val variant: CollageCardVariant = CollageCardVariant.WIDGET_PLAYER,
    val offsetXNorm: Float = 0f,
    val offsetYNorm: Float = 0f,
    val scale: Float = 0.86f,
    val rotationDeg: Float = 0f,
    val behindSubject: Boolean = true,
)

internal data class TimedLyricCue(
    val timestampMs: Long,
    val text: String,
)

internal data class LyricFrameWindow(
    val cues: List<TimedLyricCue>,
    val activeIdx: Int,
    val transitionT: Float,
)

/**
 * Shared lyric choreography engine powering both live animated Compose Video Preview
 * and the hardware-encoded MP4 frame loop so timing and motion match 1:1.
 */
internal object ShareLyricsChoreographer {
    fun normalizeTimedCues(
        rawTimedLines: List<Pair<Long, String>>,
        isSynced: Boolean,
        offsetMs: Long,
        track: FfiTrack,
        clipStartMs: Long,
        clipDurationMs: Long,
    ): List<TimedLyricCue> {
        val nonBlank = rawTimedLines
            .map { (ts, text) -> (ts - offsetMs).coerceAtLeast(0L) to text.trim() }
            .filter { it.second.isNotEmpty() }
        if (nonBlank.isEmpty()) {
            val mid = clipStartMs + (clipDurationMs / 2L)
            return listOf(
                TimedLyricCue(clipStartMs, "\"${track.title}\""),
                TimedLyricCue(mid, track.artist.ifBlank { "Ferric" }),
            )
        }
        if (isSynced) {
            return nonBlank
                .sortedBy { it.first }
                .map { (ts, text) -> TimedLyricCue(ts, text) }
        }
        val slice = nonBlank.take(8)
        val step = (clipDurationMs.coerceAtLeast(3_000L) / slice.size.coerceAtLeast(1)).coerceAtLeast(1_500L)
        return slice.mapIndexed { idx, (_, text) ->
            TimedLyricCue(clipStartMs + idx * step, text)
        }
    }

    fun evaluateAt(cues: List<TimedLyricCue>, posMs: Long): LyricFrameWindow {
        if (cues.isEmpty()) return LyricFrameWindow(emptyList(), 0, 1f)
        var activeIdx = 0
        for (i in cues.indices) {
            if (cues[i].timestampMs <= posMs) {
                activeIdx = i
            } else {
                break
            }
        }
        val lineStart = cues[activeIdx].timestampMs
        val elapsed = (posMs - lineStart).coerceAtLeast(0L)
        val linear = (elapsed / 460f).coerceIn(0f, 1f)
        val eased = 1f - (1f - linear).pow(3)
        return LyricFrameWindow(
            cues = cues,
            activeIdx = activeIdx,
            transitionT = if (activeIdx == 0 && posMs <= lineStart + 60L) 1f else eased,
        )
    }
}

object ShareCardRenderer {
    suspend fun renderAndSharePng(
        context: Context,
        track: FfiTrack,
        lyricLines: List<String>,
        aspect: ShareCardAspect,
        style: ShareCardStyle,
        coverShade: CoverShadeColors,
        fontFamilyName: String = "DM Sans",
        editorialMode: Boolean = false,
        showWatermark: Boolean = true,
        customBackgroundUri: Uri? = null,
        showPlayback: Boolean = true,
        positionMs: Long = 0L,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
        cardScale: Float = 1f,
        frameOverlay: PosterParticleEffect = PosterParticleEffect.NONE,
        overlayIntensity: Float = 0.85f,
        centerAlignLyrics: Boolean = false,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatchingCancelSafe {
            val outFile = renderToCachePng(
                context = context,
                track = track,
                lyricLines = lyricLines,
                aspect = aspect,
                style = style,
                coverShade = coverShade,
                fontFamilyName = fontFamilyName,
                editorialMode = editorialMode,
                showWatermark = showWatermark,
                customBackgroundUri = customBackgroundUri,
                showPlayback = showPlayback,
                positionMs = positionMs,
                bgOffsetX = bgOffsetX,
                bgOffsetY = bgOffsetY,
                bgScale = bgScale,
                cardScale = cardScale,
                frameOverlay = frameOverlay,
                overlayIntensity = overlayIntensity,
                centerAlignLyrics = centerAlignLyrics,
            )
            launchShareFileIntent(
                context = context,
                file = outFile,
                mimeType = "image/png",
                chooserTitle = "Share Lyrics Card",
                shareText = "${track.title} - ${track.artist}",
                clipLabel = "Ferric Lyrics Card",
            )
            outFile
        }
    }

    suspend fun saveToGalleryPng(
        context: Context,
        track: FfiTrack,
        lyricLines: List<String>,
        aspect: ShareCardAspect,
        style: ShareCardStyle,
        coverShade: CoverShadeColors,
        fontFamilyName: String = "DM Sans",
        editorialMode: Boolean = false,
        showWatermark: Boolean = true,
        customBackgroundUri: Uri? = null,
        showPlayback: Boolean = true,
        positionMs: Long = 0L,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
        cardScale: Float = 1f,
        frameOverlay: PosterParticleEffect = PosterParticleEffect.NONE,
        overlayIntensity: Float = 0.85f,
        centerAlignLyrics: Boolean = false,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancelSafe {
            val cacheFile = renderToCachePng(
                context = context,
                track = track,
                lyricLines = lyricLines,
                aspect = aspect,
                style = style,
                coverShade = coverShade,
                fontFamilyName = fontFamilyName,
                editorialMode = editorialMode,
                showWatermark = showWatermark,
                customBackgroundUri = customBackgroundUri,
                showPlayback = showPlayback,
                positionMs = positionMs,
                bgOffsetX = bgOffsetX,
                bgOffsetY = bgOffsetY,
                bgScale = bgScale,
                cardScale = cardScale,
                frameOverlay = frameOverlay,
                overlayIntensity = overlayIntensity,
                centerAlignLyrics = centerAlignLyrics,
            )
            saveFileToGallery(
                context = context,
                sourceFile = cacheFile,
                fileName = buildExportFileName(track.title, "png"),
                mimeType = "image/png",
                isVideo = false,
            )
        }
    }

    suspend fun renderAndShareCollagePng(
        context: Context,
        items: List<ShareCollageItem>,
        aspect: ShareCardAspect,
        coverShade: CoverShadeColors,
        style: ShareCardStyle = ShareCardStyle.LIQUID_GLASS,
        fontFamilyName: String = "DM Sans",
        editorialMode: Boolean = false,
        showWatermark: Boolean = true,
        particleEffect: PosterParticleEffect = PosterParticleEffect.STARDUST,
        overlayIntensity: Float = 0.85f,
        customBackgroundUri: Uri? = null,
        backdropTrackCoverUrl: String? = null,
        bgDarken: Float = 0.22f,
        bgBlurFraction: Float = 0f,
        subjectCutoutEnabled: Boolean = false,
        subjectCutoutEffect: SubjectCutoutEffect = SubjectCutoutEffect.NONE,
        subjectDetectionMode: SubjectDetectionMode = SubjectDetectionMode.FULL_SUBJECT,
        subjectSensitivity: Float = 0.58f,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatchingCancelSafe {
            val outFile = renderCollageToCachePng(
                context = context,
                items = items,
                aspect = aspect,
                coverShade = coverShade,
                style = style,
                fontFamilyName = fontFamilyName,
                editorialMode = editorialMode,
                showWatermark = showWatermark,
                particleEffect = particleEffect,
                overlayIntensity = overlayIntensity,
                customBackgroundUri = customBackgroundUri,
                backdropTrackCoverUrl = backdropTrackCoverUrl,
                bgDarken = bgDarken,
                bgBlurFraction = bgBlurFraction,
                subjectCutoutEnabled = subjectCutoutEnabled,
                subjectCutoutEffect = subjectCutoutEffect,
                subjectDetectionMode = subjectDetectionMode,
                subjectSensitivity = subjectSensitivity,
                bgOffsetX = bgOffsetX,
                bgOffsetY = bgOffsetY,
                bgScale = bgScale,
            )
            val headline = items.firstOrNull()?.track?.let { "${it.title} - ${it.artist}" } ?: "Ferric Poster"
            launchShareFileIntent(
                context = context,
                file = outFile,
                mimeType = "image/png",
                chooserTitle = "Share Music Poster",
                shareText = headline,
                clipLabel = "Ferric Music Poster",
            )
            outFile
        }
    }

    suspend fun saveCollageToGalleryPng(
        context: Context,
        items: List<ShareCollageItem>,
        aspect: ShareCardAspect,
        coverShade: CoverShadeColors,
        style: ShareCardStyle = ShareCardStyle.LIQUID_GLASS,
        fontFamilyName: String = "DM Sans",
        editorialMode: Boolean = false,
        showWatermark: Boolean = true,
        particleEffect: PosterParticleEffect = PosterParticleEffect.STARDUST,
        overlayIntensity: Float = 0.85f,
        customBackgroundUri: Uri? = null,
        backdropTrackCoverUrl: String? = null,
        bgDarken: Float = 0.22f,
        bgBlurFraction: Float = 0f,
        subjectCutoutEnabled: Boolean = false,
        subjectCutoutEffect: SubjectCutoutEffect = SubjectCutoutEffect.NONE,
        subjectDetectionMode: SubjectDetectionMode = SubjectDetectionMode.FULL_SUBJECT,
        subjectSensitivity: Float = 0.58f,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancelSafe {
            val cacheFile = renderCollageToCachePng(
                context = context,
                items = items,
                aspect = aspect,
                coverShade = coverShade,
                style = style,
                fontFamilyName = fontFamilyName,
                editorialMode = editorialMode,
                showWatermark = showWatermark,
                particleEffect = particleEffect,
                overlayIntensity = overlayIntensity,
                customBackgroundUri = customBackgroundUri,
                backdropTrackCoverUrl = backdropTrackCoverUrl,
                bgDarken = bgDarken,
                bgBlurFraction = bgBlurFraction,
                subjectCutoutEnabled = subjectCutoutEnabled,
                subjectCutoutEffect = subjectCutoutEffect,
                subjectDetectionMode = subjectDetectionMode,
                subjectSensitivity = subjectSensitivity,
                bgOffsetX = bgOffsetX,
                bgOffsetY = bgOffsetY,
                bgScale = bgScale,
            )
            val baseName = items.firstOrNull()?.track?.title ?: "ferric_poster"
            saveFileToGallery(
                context = context,
                sourceFile = cacheFile,
                fileName = buildExportFileName(baseName, "png"),
                mimeType = "image/png",
                isVideo = false,
            )
        }
    }

    internal suspend fun launchShareFileIntent(
        context: Context,
        file: File,
        mimeType: String,
        chooserTitle: String,
        shareText: String,
        clipLabel: String,
    ) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, shareText)
            clipData = ClipData.newRawUri(clipLabel, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        withContext(Dispatchers.Main) {
            context.startActivity(chooser)
        }
    }

    internal fun buildExportFileName(title: String, ext: String): String {
        val cleanTitle = title
            .replace(Regex("[^A-Za-z0-9_\\-]+"), "_")
            .trim('_')
            .ifBlank { "ferric" }
            .take(36)
        return "${cleanTitle}_${System.currentTimeMillis() / 1000L}.$ext"
    }

    internal fun saveFileToGallery(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        isVideo: Boolean,
    ): String {
        val baseDirName = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val displayFolder = if (isVideo) "Movies/Ferric" else "Pictures/Ferric"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$baseDirName/Ferric")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(collection, values)
                ?: error("Failed to create gallery entry")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input -> input.copyTo(out) }
                } ?: error("Failed to write gallery file")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            return "$displayFolder/$fileName"
        }
        val targetDir = File(
            Environment.getExternalStoragePublicDirectory(baseDirName),
            "Ferric",
        ).apply { mkdirs() }
        val dest = File(targetDir, fileName)
        sourceFile.copyTo(dest, overwrite = true)
        runCatching {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(dest.absolutePath),
                arrayOf(mimeType),
                null,
            )
        }
        return dest.absolutePath
    }

    private suspend fun renderToCachePng(
        context: Context,
        track: FfiTrack,
        lyricLines: List<String>,
        aspect: ShareCardAspect,
        style: ShareCardStyle,
        coverShade: CoverShadeColors,
        fontFamilyName: String,
        editorialMode: Boolean,
        showWatermark: Boolean,
        customBackgroundUri: Uri?,
        showPlayback: Boolean = true,
        positionMs: Long = 0L,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
        cardScale: Float = 1f,
        frameOverlay: PosterParticleEffect = PosterParticleEffect.NONE,
        overlayIntensity: Float = 0.85f,
        centerAlignLyrics: Boolean = false,
    ): File {
        val artBitmap = fetchBitmap(context, track.thumbnailUrl, maxSize = 512)
        val customBgBitmap = if (customBackgroundUri != null) {
            fetchBitmap(context, customBackgroundUri, maxSize = 1920)
        } else {
            null
        }
        val bitmap = createBitmap(aspect.widthPx, aspect.heightPx, Bitmap.Config.ARGB_8888)
        val outDir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
        val staleCutoff = System.currentTimeMillis() - 120_000L
        outDir.listFiles()?.forEach { f ->
            if (f.name.startsWith("ferric_lyrics_card") && f.name.endsWith(".png") && f.lastModified() < staleCutoff) {
                runCatching { f.delete() }
            }
        }
        val outFile = File(outDir, "ferric_lyrics_card_${System.currentTimeMillis()}.png")
        val typeface = resolveCardTypeface(context, fontFamilyName, editorialMode)
        try {
            val canvas = Canvas(bitmap)
            drawCard(
                context = context,
                canvas = canvas,
                w = aspect.widthPx,
                h = aspect.heightPx,
                track = track,
                lines = lyricLines,
                style = style,
                shade = coverShade,
                artBitmap = artBitmap,
                backdropBitmap = customBgBitmap ?: artBitmap,
                hasCustomBackground = customBgBitmap != null,
                showWatermark = showWatermark,
                typeface = typeface,
                showPlayback = showPlayback,
                positionMs = positionMs,
                bgOffsetX = if (customBgBitmap != null) bgOffsetX else 0f,
                bgOffsetY = if (customBgBitmap != null) bgOffsetY else 0f,
                bgScale = if (customBgBitmap != null) bgScale else 1f,
                cardScale = cardScale,
                frameOverlay = frameOverlay,
                overlayIntensity = overlayIntensity,
                centerAlignLyrics = centerAlignLyrics,
            )
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 96, fos)
            }
        } finally {
            bitmap.recycle()
            if (customBgBitmap != null && customBgBitmap !== artBitmap) {
                runCatching { customBgBitmap.recycle() }
            }
            artBitmap?.let { runCatching { it.recycle() } }
        }
        return outFile
    }

    private suspend fun renderCollageToCachePng(
        context: Context,
        items: List<ShareCollageItem>,
        aspect: ShareCardAspect,
        coverShade: CoverShadeColors,
        style: ShareCardStyle,
        fontFamilyName: String,
        editorialMode: Boolean,
        showWatermark: Boolean,
        particleEffect: PosterParticleEffect,
        overlayIntensity: Float = 0.85f,
        customBackgroundUri: Uri?,
        backdropTrackCoverUrl: String? = null,
        bgDarken: Float,
        bgBlurFraction: Float,
        subjectCutoutEnabled: Boolean,
        subjectCutoutEffect: SubjectCutoutEffect = SubjectCutoutEffect.NONE,
        subjectDetectionMode: SubjectDetectionMode = SubjectDetectionMode.FULL_SUBJECT,
        subjectSensitivity: Float = 0.58f,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
    ): File {
        val w = aspect.widthPx
        val h = aspect.heightPx
        val primaryArtUrl = backdropTrackCoverUrl ?: items.firstOrNull()?.track?.thumbnailUrl
        val bgSource = customBackgroundUri ?: primaryArtUrl
        val rawBgPhoto = fetchBitmap(context, bgSource, maxSize = 1920)
        val effOx = if (customBackgroundUri != null) bgOffsetX else 0f
        val effOy = if (customBackgroundUri != null) bgOffsetY else 0f
        val effScale = if (customBackgroundUri != null) bgScale.coerceIn(1f, 2.8f) else 1f
        val clampedBlur = bgBlurFraction.coerceIn(0f, 1f)
        val cutoutBmp = if (subjectCutoutEnabled && rawBgPhoto != null && !rawBgPhoto.isRecycled && (items.any { it.behindSubject } || subjectCutoutEffect != SubjectCutoutEffect.NONE)) {
            val croppedForSeg = SubjectCutoutHelper.cropCenterToTarget(
                src = rawBgPhoto,
                targetW = w,
                targetH = h,
                offsetX = effOx,
                offsetY = effOy,
                bgScale = effScale,
            )
            val rawCutout = try {
                SubjectCutoutHelper.extractSubjectCutout(
                    context = context,
                    croppedBackdrop = croppedForSeg,
                    darkenFraction = bgDarken,
                    mode = subjectDetectionMode,
                    sensitivity = subjectSensitivity,
                )
            } finally {
                croppedForSeg.recycle()
            }
            if (rawCutout != null && subjectCutoutEffect != SubjectCutoutEffect.NONE) {
                val styled = SubjectCutoutHelper.applyCutoutEffect(
                    cutoutBmp = rawCutout,
                    effect = subjectCutoutEffect,
                    accentArgb = coverShade.accent.toArgb(),
                )
                if (styled !== rawCutout) rawCutout.recycle()
                styled
            } else {
                rawCutout
            }
        } else {
            null
        }
        val bgPhoto = if (rawBgPhoto != null && !rawBgPhoto.isRecycled && clampedBlur > 0.02f) {
            val blurRadius = (clampedBlur * 18f).roundToInt().coerceIn(2, 18)
            buildVibratedGaussianCrop(rawBgPhoto, radius = blurRadius, saturation = 1.04f)
        } else {
            rawBgPhoto
        }
        val artCache = LinkedHashMap<String, Bitmap?>()
        for (item in items) {
            val url = item.track.thumbnailUrl
            if (!url.isNullOrBlank() && !artCache.containsKey(url)) {
                artCache[url] = fetchBitmap(context, url, maxSize = 512)
            }
        }
        val bitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val outDir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
        val staleCutoff = System.currentTimeMillis() - 120_000L
        outDir.listFiles()?.forEach { f ->
            if (f.name.startsWith("ferric_photo_cards") && f.name.endsWith(".png") && f.lastModified() < staleCutoff) {
                runCatching { f.delete() }
            }
        }
        val outFile = File(outDir, "ferric_photo_cards_${System.currentTimeMillis()}.png")
        val typeface = resolveCardTypeface(context, fontFamilyName, editorialMode)
        val regularTypeface = Typeface.create(typeface, Typeface.NORMAL)

        var backdropBmp: Bitmap? = null
        try {
            val canvas = Canvas(bitmap)
            backdropBmp = createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val bgCanvas = Canvas(backdropBmp)
            drawShareBackdrop(
                canvas = bgCanvas,
                w = w,
                h = h,
                style = if (bgPhoto != null) ShareCardStyle.LIQUID_GLASS else style,
                shade = coverShade,
                backdropBitmap = bgPhoto,
                hasCustomBackground = customBackgroundUri != null,
                bgOffsetX = effOx,
                bgOffsetY = effOy,
                bgScale = effScale,
            )
            val darkenAlpha = (bgDarken.coerceIn(0f, 0.85f) * 255f).roundToInt()
            if (darkenAlpha > 0) {
                bgCanvas.drawColor(Color.argb(darkenAlpha, 0, 0, 0))
            }
            canvas.drawBitmap(backdropBmp, 0f, 0f, null)

            val accent = coverShade.accent.toArgb()
            val cardRimCorners = ArrayList<Pair<Float, Float>>(items.size)
            val isGlassCard = style == ShareCardStyle.LIQUID_GLASS || style == ShareCardStyle.FROSTED
            val isFrostedCard = style == ShareCardStyle.FROSTED

            fun renderSingleCardLayer(item: ShareCollageItem) {
                val baseW: Float
                val baseH: Float
                val corner: Float
                when (item.variant) {
                    CollageCardVariant.WIDGET_PLAYER -> {
                        baseW = 455f
                        baseH = 680f
                        corner = 52f
                    }
                    CollageCardVariant.LYRIC_CARD -> {
                        baseW = 560f
                        baseH = 590f
                        corner = 52f
                    }
                    CollageCardVariant.VINYL_DISC -> {
                        baseW = 620f
                        baseH = 440f
                        corner = 48f
                    }
                    CollageCardVariant.MINI_PILL -> {
                        baseW = 600f
                        baseH = 162f
                        corner = 81f
                    }
                }
                val cw = baseW.roundToInt()
                val ch = baseH.roundToInt()
                val centerX = w * (0.5f + item.offsetXNorm)
                val centerY = h * (0.5f + item.offsetYNorm)

                val cardSurfaceBmp = createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
                try {
                val cardCanvas = Canvas(cardSurfaceBmp)
                val cardLocalRect = RectF(0f, 0f, baseW, baseH)
                val clipPath = Path().apply { addRoundRect(cardLocalRect, corner, corner, Path.Direction.CW) }

                if (isGlassCard) {
                    val pad = 96
                    val localBg = createBitmap(cw + pad * 2, ch + pad * 2, Bitmap.Config.ARGB_8888)
                    val glassBmp = try {
                        val localCanvas = Canvas(localBg)
                        localCanvas.withSave {
                            translate((cw + pad * 2) * 0.5f, (ch + pad * 2) * 0.5f)
                            rotate(-item.rotationDeg)
                            scale(1f / item.scale.coerceAtLeast(0.25f), 1f / item.scale.coerceAtLeast(0.25f))
                            translate(-centerX, -centerY)
                            drawBitmap(backdropBmp!!, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                        }
                        buildLiquidGlassCardBitmap(
                            backdropBmp = localBg,
                            cardRect = RectF(pad.toFloat(), pad.toFloat(), pad + baseW, pad + baseH),
                            cornerRadius = corner,
                            glassTintArgb = coverShade.glassTint.toArgb(),
                            sharpDiagonals = false,
                            blurRadius = if (isFrostedCard) 14 else 7,
                            frosted = isFrostedCard,
                        )
                    } finally {
                        localBg.recycle()
                    }
                    try {
                        cardCanvas.withSave {
                            clipPath(clipPath)
                            drawBitmap(glassBmp, null, cardLocalRect, Paint(Paint.FILTER_BITMAP_FLAG))
                        }
                    } finally {
                        glassBmp.recycle()
                    }
                } else {
                    val matteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = if (style == ShareCardStyle.AMOLED) {
                            Color.argb(248, 12, 13, 17)
                        } else {
                            Color.argb(196, 18, 22, 34)
                        }
                    }
                    cardCanvas.drawRoundRect(cardLocalRect, corner, corner, matteFill)
                }

                drawCardSpecBorder(cardCanvas, cardLocalRect, corner, isLiquid = isGlassCard, style = style)
                val trackArt = item.track.thumbnailUrl?.let { artCache[it] }
                drawCollageCardContent(
                    context = context,
                    canvas = cardCanvas,
                    w = baseW,
                    h = baseH,
                    item = item,
                    artBitmap = trackArt,
                    accentArgb = accent,
                    boldTypeface = typeface,
                    regularTypeface = regularTypeface,
                )

                val tiltY = (-item.offsetXNorm * 24f).coerceIn(-10f, 10f)
                val tiltX = (item.offsetYNorm * 14f).coerceIn(-6f, 6f)
                val camera = Camera()
                val perspectiveMatrix = Matrix()
                camera.save()
                camera.setLocation(0f, 0f, -26f)
                camera.rotateX(tiltX)
                camera.rotateY(tiltY)
                camera.getMatrix(perspectiveMatrix)
                camera.restore()
                perspectiveMatrix.preTranslate(-centerX, -centerY)
                perspectiveMatrix.postTranslate(centerX, centerY)

                canvas.withSave {
                    concat(perspectiveMatrix)
                    translate(centerX, centerY)
                    rotate(item.rotationDeg)
                    scale(item.scale, item.scale)

                    // Dual-layer physically grounded shadow (soft ambient + crisp contact shadow)
                    val ambientRect = RectF(-baseW * 0.5f, -baseH * 0.5f + 26f, baseW * 0.5f, baseH * 0.5f + 26f)
                    val ambientShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(132, 0, 0, 0)
                        maskFilter = BlurMaskFilter(44f, BlurMaskFilter.Blur.NORMAL)
                    }
                    drawRoundRect(ambientRect, corner, corner, ambientShadowPaint)

                    val contactRect = RectF(-baseW * 0.5f, -baseH * 0.5f + 8f, baseW * 0.5f, baseH * 0.5f + 8f)
                    val contactShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(92, 0, 0, 0)
                        maskFilter = BlurMaskFilter(14f, BlurMaskFilter.Blur.NORMAL)
                    }
                    drawRoundRect(contactRect, corner, corner, contactShadowPaint)

                    drawBitmap(cardSurfaceBmp, -baseW * 0.5f, -baseH * 0.5f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                }

                val cornerPts = floatArrayOf(baseW * 0.48f, -baseH * 0.48f)
                val fullCornerMat = Matrix().apply {
                    setTranslate(centerX, centerY)
                    preRotate(item.rotationDeg)
                    preScale(item.scale, item.scale)
                    postConcat(perspectiveMatrix)
                }
                fullCornerMat.mapPoints(cornerPts)
                cardRimCorners.add(cornerPts[0] to cornerPts[1])
                } finally {
                    cardSurfaceBmp.recycle()
                }
            }

            if (cutoutBmp != null) {
                items.filter { it.behindSubject }.forEach(::renderSingleCardLayer)
                canvas.drawBitmap(cutoutBmp, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                items.filter { !it.behindSubject }.forEach(::renderSingleCardLayer)
            } else {
                items.forEach(::renderSingleCardLayer)
            }
            backdropBmp.recycle()
            backdropBmp = null

            drawPosterParticleEffects(
                canvas = canvas,
                w = w.toFloat(),
                h = h.toFloat(),
                cardRimCorners = cardRimCorners,
                effect = particleEffect,
                accentArgb = accent,
                intensity = overlayIntensity,
                metaLabel = items.firstOrNull()?.track?.let { "${it.artist.uppercase()} · 33⅓" } ?: "FERRIC ARCHIVE",
            )

            if (showWatermark) {
                drawOutsideWatermark(
                    context = context,
                    canvas = canvas,
                    w = w,
                    wmCenterY = h - 76f,
                )
            }

            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 96, fos)
            }
        } finally {
            backdropBmp?.let { if (!it.isRecycled) it.recycle() }
            bitmap.recycle()
            cutoutBmp?.recycle()
            if (bgPhoto != null && bgPhoto !== rawBgPhoto) {
                runCatching { bgPhoto.recycle() }
            }
            rawBgPhoto?.let { runCatching { it.recycle() } }
            artCache.values.forEach { bmp -> bmp?.let { runCatching { it.recycle() } } }
        }
        return outFile
    }

    private fun drawCollageCardContent(
        context: Context,
        canvas: Canvas,
        w: Float,
        h: Float,
        item: ShareCollageItem,
        artBitmap: Bitmap?,
        accentArgb: Int,
        boldTypeface: Typeface,
        regularTypeface: Typeface,
    ) {
        val track = item.track
        when (item.variant) {
            CollageCardVariant.WIDGET_PLAYER -> {
                val padX = 32f
                // Top header: subtle outline icon + "Ferric" + ••• dots
                val hdrY = 34f
                ContextCompat.getDrawable(context, R.drawable.ic_ferric_mark_outline)?.mutate()?.let { d ->
                    val wrapped = DrawableCompat.wrap(d)
                    DrawableCompat.setTint(wrapped, Color.argb(232, 255, 255, 255))
                    wrapped.setBounds(padX.roundToInt(), (hdrY - 13f).roundToInt(), (padX + 26f).roundToInt(), (hdrY + 13f).roundToInt())
                    wrapped.draw(canvas)
                }
                val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(232, 255, 255, 255)
                    textSize = 22f
                    typeface = boldTypeface
                    setShadowLayer(4f, 0f, 1.5f, Color.argb(120, 0, 0, 0))
                }
                canvas.drawText("Ferric", padX + 34f, hdrY + 8f, brandPaint)
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(175, 255, 255, 255) }
                for (dIdx in 0..2) {
                    canvas.drawCircle(w - padX - 18f + dIdx * 8f, hdrY, 2.4f, dotPaint)
                }

                // Large bold full-bleed framed artwork balancing portrait proportions
                val artSide = (w - padX * 2f) * 0.88f
                val artLeft = (w - artSide) * 0.5f
                val artTop = 58f
                val artRect = RectF(artLeft, artTop, artLeft + artSide, artTop + artSide)
                drawRoundedArtwork(canvas, artRect, 26f, artBitmap, accentArgb)

                // Title & Artist + right subtle heart outline
                val metaTop = artTop + artSide + 16f
                val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 31f
                    typeface = boldTypeface
                    setShadowLayer(5.5f, 0f, 1.8f, Color.argb(135, 0, 0, 0))
                }
                val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(222, 224, 230, 242)
                    textSize = 22f
                    typeface = regularTypeface
                    setShadowLayer(4.5f, 0f, 1.5f, Color.argb(120, 0, 0, 0))
                }
                val metaW = (w - padX * 2f - 38f).roundToInt().coerceAtLeast(100)
                val titleLayout = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titlePaint, metaW)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                val artistLayout = StaticLayout.Builder.obtain(track.artist, 0, track.artist.length, artistPaint, metaW)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                canvas.withTranslation(padX, metaTop) { titleLayout.draw(this) }
                canvas.withTranslation(padX, metaTop + titleLayout.height + 3f) { artistLayout.draw(this) }

                // Timeline progress bar with generous vertical separation below Artist
                val barY = h - 134f
                val barPaintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(75, 255, 255, 255)
                    strokeWidth = 7.5f
                    strokeCap = Paint.Cap.ROUND
                }
                val barPaintFg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(245, 255, 255, 255)
                    strokeWidth = 7.5f
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawLine(padX, barY, w - padX, barY, barPaintBg)
                val fillEnd = padX + (w - padX * 2f) * 0.42f
                canvas.drawLine(padX, barY, fillEnd, barY, barPaintFg)
                canvas.drawCircle(fillEnd, barY, 8.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })

                // Larger crisp Transport buttons (Prev · Play/Pause · Next)
                drawTransportGlyphs(
                    canvas = canvas,
                    centerX = w * 0.5f,
                    centerY = h - 82f,
                    spacing = 104f,
                    buttonScale = 1.18f,
                )

                // Clean Volume Bar below Transport controls
                drawVolumeBar(
                    canvas = canvas,
                    leftX = padX,
                    rightX = w - padX,
                    centerY = h - 30f,
                    fillFraction = 0.72f,
                    barScale = 0.96f,
                )
            }
            CollageCardVariant.LYRIC_CARD -> {
                val padX = 36f
                val artSize = 114f
                val artTop = 34f
                drawRoundedArtwork(canvas, RectF(padX, artTop, padX + artSize, artTop + artSize), 20f, artBitmap, accentArgb)
                val tx = padX + artSize + 20f
                val tw = (w - tx - padX).roundToInt().coerceAtLeast(120)
                val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 33f
                    typeface = boldTypeface
                    setShadowLayer(5.5f, 0f, 1.5f, Color.argb(135, 0, 0, 0))
                }
                val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(220, 224, 229, 240)
                    textSize = 24f
                    typeface = regularTypeface
                    setShadowLayer(4f, 0f, 1.5f, Color.argb(120, 0, 0, 0))
                }
                val tl = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titlePaint, tw)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                val al = StaticLayout.Builder.obtain(track.artist, 0, track.artist.length, artistPaint, tw)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                canvas.withTranslation(tx, artTop + 12f) { tl.draw(this) }
                canvas.withTranslation(tx, artTop + 18f + tl.height) { al.draw(this) }

                val lyricText = item.lyricExcerpt.trim().ifBlank { "\"${track.title}\"" }
                val lyricW = (w - padX * 2f).roundToInt().coerceAtLeast(160)
                val lyricTopY = artTop + artSize + 28f
                val maxLyricH = (h - lyricTopY - 28f).coerceAtLeast(120f)
                var textSize = 40f
                var lyricLayout: StaticLayout
                while (true) {
                    val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        this.textSize = textSize
                        typeface = boldTypeface
                        setShadowLayer(6f, 0f, 2f, Color.argb(145, 0, 0, 0))
                    }
                    lyricLayout = StaticLayout.Builder.obtain(lyricText, 0, lyricText.length, lyricPaint, lyricW)
                        .setLineSpacing(6f, 1.08f)
                        .build()
                    if (lyricLayout.height <= maxLyricH || textSize <= 22f) break
                    textSize *= 0.88f
                }
                canvas.withTranslation(padX, lyricTopY) { lyricLayout.draw(this) }
            }
            CollageCardVariant.VINYL_DISC -> {
                val pad = 34f
                val sleeveSide = h - pad * 2f - 64f
                val sleeveTop = pad
                val discCenterX = pad + sleeveSide * 0.86f
                val discCenterY = sleeveTop + sleeveSide * 0.5f
                val discR = sleeveSide * 0.46f

                val discShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(110, 0, 0, 0)
                }
                canvas.drawCircle(discCenterX + 4f, discCenterY + 6f, discR, discShadow)
                val vinylBase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        discCenterX,
                        discCenterY,
                        discR.coerceAtLeast(4f),
                        intArrayOf(
                            Color.rgb(34, 36, 42),
                            Color.rgb(16, 17, 21),
                            Color.rgb(26, 28, 34),
                            Color.rgb(11, 12, 15),
                        ),
                        floatArrayOf(0f, 0.46f, 0.72f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawCircle(discCenterX, discCenterY, discR, vinylBase)
                val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        discCenterX - discR,
                        discCenterY - discR,
                        discCenterX + discR,
                        discCenterY + discR,
                        intArrayOf(
                            Color.TRANSPARENT,
                            Color.argb(38, 255, 255, 255),
                            Color.TRANSPARENT,
                            Color.argb(26, 255, 255, 255),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 0.36f, 0.52f, 0.74f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawCircle(discCenterX, discCenterY, discR, sheenPaint)
                val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 1.4f
                    color = Color.argb(38, 255, 255, 255)
                }
                for (ring in 1..6) {
                    val rr = discR * (0.44f + ring * 0.085f)
                    canvas.drawCircle(discCenterX, discCenterY, rr, groovePaint)
                }
                val labelR = discR * 0.34f
                drawRoundedArtwork(
                    canvas,
                    RectF(discCenterX - labelR, discCenterY - labelR, discCenterX + labelR, discCenterY + labelR),
                    labelR,
                    artBitmap,
                    accentArgb,
                )
                canvas.drawCircle(
                    discCenterX,
                    discCenterY,
                    labelR,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 2.4f
                        color = Color.argb(145, 255, 255, 255)
                    },
                )
                canvas.drawCircle(discCenterX, discCenterY, 8.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(16, 17, 21) })

                val sleeveRect = RectF(pad, sleeveTop, pad + sleeveSide, sleeveTop + sleeveSide)
                drawRoundedArtwork(canvas, sleeveRect, 20f, artBitmap, accentArgb)
                canvas.drawRoundRect(
                    sleeveRect,
                    20f,
                    20f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 2.2f
                        color = Color.argb(120, 255, 255, 255)
                    },
                )

                val metaTop = sleeveTop + sleeveSide + 14f
                val metaW = (w - pad * 2f).roundToInt().coerceAtLeast(140)
                val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 31f
                    typeface = boldTypeface
                    setShadowLayer(5f, 0f, 1.5f, Color.argb(135, 0, 0, 0))
                }
                val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(215, 224, 230, 242)
                    textSize = 21f
                    typeface = regularTypeface
                }
                val tl = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titlePaint, metaW)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                val sub = "${track.artist}  ·  LP 33⅓"
                val al = StaticLayout.Builder.obtain(sub, 0, sub.length, artistPaint, metaW)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                canvas.withTranslation(pad, metaTop) { tl.draw(this) }
                canvas.withTranslation(pad, metaTop + tl.height + 2f) { al.draw(this) }
            }
            CollageCardVariant.MINI_PILL -> {
                val artSide = h - 30f
                val artLeft = 20f
                val artTop = 15f
                drawRoundedArtwork(canvas, RectF(artLeft, artTop, artLeft + artSide, artTop + artSide), artSide * 0.5f, artBitmap, accentArgb)
                val tx = artLeft + artSide + 22f
                val tw = (w - tx - 72f).roundToInt().coerceAtLeast(100)
                val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 31f
                    typeface = boldTypeface
                    setShadowLayer(5f, 0f, 1.5f, Color.argb(135, 0, 0, 0))
                }
                val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(220, 224, 229, 240)
                    textSize = 23f
                    typeface = regularTypeface
                    setShadowLayer(4f, 0f, 1.5f, Color.argb(120, 0, 0, 0))
                }
                val tl = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titlePaint, tw)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                val al = StaticLayout.Builder.obtain(track.artist, 0, track.artist.length, artistPaint, tw)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                val textBlockH = tl.height + al.height + 6f
                val textTop = (h - textBlockH) * 0.5f
                canvas.withTranslation(tx, textTop) { tl.draw(this) }
                canvas.withTranslation(tx, textTop + tl.height + 6f) { al.draw(this) }

                val pausePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 255, 255, 255) }
                val px = w - 46f
                val py = h * 0.5f
                canvas.drawRoundRect(RectF(px - 10f, py - 12f, px - 3f, py + 12f), 2f, 2f, pausePaint)
                canvas.drawRoundRect(RectF(px + 3f, py - 12f, px + 10f, py + 12f), 2f, 2f, pausePaint)
            }
        }
    }

    internal fun resolveCardTypeface(context: Context, fontName: String, editorial: Boolean): Typeface {
        if (editorial) return Typeface.create(Typeface.SERIF, Typeface.BOLD)
        val resId = when (fontName.trim().lowercase()) {
            "figtree", "plus jakarta sans" -> R.font.figtree
            "space grotesk" -> R.font.space_grotesk
            "jetbrains mono", "mono" -> R.font.jetbrains_mono
            else -> R.font.dm_sans
        }
        val base = runCatching { ResourcesCompat.getFont(context, resId) }.getOrNull()
        return if (base != null) Typeface.create(base, Typeface.BOLD) else Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    internal suspend fun fetchBitmap(context: Context, source: Any?, maxSize: Int): Bitmap? {
        if (source == null || (source is String && source.isBlank())) return null
        return runCatchingCancelSafe {
            val loader = SingletonImageLoader.get(context.applicationContext)
            val req = ImageRequest.Builder(context.applicationContext)
                .data(if (source is String) ArtworkUrls.forTarget(source, maxSize) else source)
                .size(maxSize, maxSize)
                .allowHardware(false)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build()
            (loader.execute(req) as? SuccessResult)?.image?.toBitmap()?.takeIf { !it.isRecycled }
        }.getOrNull()
    }

    internal fun drawCenterCroppedBitmap(
        canvas: Canvas,
        bmp: Bitmap,
        w: Int,
        h: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        bgScale: Float = 1f,
    ) {
        if (bmp.isRecycled) return
        val scaleW = maxOf(
            w.toFloat() / bmp.width.coerceAtLeast(1),
            h.toFloat() / bmp.height.coerceAtLeast(1),
        )
        val drawW = bmp.width * scaleW
        val drawH = bmp.height * scaleW
        val left = (w - drawW) * 0.5f
        val top = (h - drawH) * 0.5f
        val effScale = bgScale.coerceIn(1f, 2.8f)
        val maxOx = (((drawW * effScale) - w) * 0.5f / w.toFloat().coerceAtLeast(1f)).coerceAtLeast(0f)
        val maxOy = (((drawH * effScale) - h) * 0.5f / h.toFloat().coerceAtLeast(1f)).coerceAtLeast(0f)
        val clampedOx = offsetX.coerceIn(-maxOx, maxOx)
        val clampedOy = offsetY.coerceIn(-maxOy, maxOy)
        canvas.withSave {
            translate(clampedOx * w, clampedOy * h)
            scale(effScale, effScale, w * 0.5f, h * 0.5f)
            drawBitmap(
                bmp,
                null,
                RectF(left, top, left + drawW, top + drawH),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
            )
        }
    }

    internal fun drawRoundedArtwork(
        canvas: Canvas,
        rect: RectF,
        corner: Float,
        artBitmap: Bitmap?,
        fallbackColorArgb: Int,
    ) {
        if (artBitmap != null && !artBitmap.isRecycled) {
            canvas.withSave {
                val clipPath = Path().apply {
                    addRoundRect(rect, corner, corner, Path.Direction.CW)
                }
                clipPath(clipPath)
                drawBitmap(artBitmap, null, rect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        } else {
            canvas.drawRoundRect(
                rect,
                corner,
                corner,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fallbackColorArgb },
            )
        }
    }

    internal fun drawTransportGlyphs(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        spacing: Float,
        buttonScale: Float,
    ) {
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 255, 255)
            style = Paint.Style.FILL
            setShadowLayer(4f, 0f, 1.5f, Color.argb(120, 0, 0, 0))
        }
        // Previous icon
        val px = centerX - spacing
        val sz = 14f * buttonScale
        canvas.drawRoundRect(RectF(px - sz - 5f * buttonScale, centerY - sz, px - sz - 1f * buttonScale, centerY + sz), 2f, 2f, glyphPaint)
        val prevTri = Path().apply {
            moveTo(px - sz + 1f, centerY)
            lineTo(px + sz * 0.6f, centerY - sz)
            lineTo(px + sz * 0.6f, centerY + sz)
            close()
        }
        canvas.drawPath(prevTri, glyphPaint)

        // Pause icon (white bars or soft pill backing)
        val barW = 6f * buttonScale
        val barH = 16f * buttonScale
        val barGap = 5f * buttonScale
        canvas.drawRoundRect(RectF(centerX - barGap - barW, centerY - barH, centerX - barGap, centerY + barH), 3f, 3f, glyphPaint)
        canvas.drawRoundRect(RectF(centerX + barGap, centerY - barH, centerX + barGap + barW, centerY + barH), 3f, 3f, glyphPaint)

        // Next icon
        val nx = centerX + spacing
        val nextTri = Path().apply {
            moveTo(nx + sz - 1f, centerY)
            lineTo(nx - sz * 0.6f, centerY - sz)
            lineTo(nx - sz * 0.6f, centerY + sz)
            close()
        }
        canvas.drawPath(nextTri, glyphPaint)
        canvas.drawRoundRect(RectF(nx + sz + 1f * buttonScale, centerY - sz, nx + sz + 5f * buttonScale, centerY + sz), 2f, 2f, glyphPaint)
    }

    internal fun drawVolumeBar(
        canvas: Canvas,
        leftX: Float,
        rightX: Float,
        centerY: Float,
        fillFraction: Float = 0.72f,
        barScale: Float = 1f,
    ) {
        val iconSize = 11f * barScale
        val iconColor = Color.argb(215, 232, 236, 245)
        val speakerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = iconColor
            style = Paint.Style.FILL
        }
        val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = iconColor
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * barScale
            strokeCap = Paint.Cap.ROUND
        }

        fun drawSpeakerIcon(cx: Float, cy: Float, highWave: Boolean) {
            val s = iconSize
            val path = Path().apply {
                moveTo(cx - s * 0.85f, cy - s * 0.34f)
                lineTo(cx - s * 0.38f, cy - s * 0.34f)
                lineTo(cx + s * 0.14f, cy - s * 0.82f)
                lineTo(cx + s * 0.14f, cy + s * 0.82f)
                lineTo(cx - s * 0.38f, cy + s * 0.34f)
                lineTo(cx - s * 0.85f, cy + s * 0.34f)
                close()
            }
            canvas.drawPath(path, speakerFill)
            canvas.drawArc(
                RectF(cx + s * 0.04f, cy - s * 0.48f, cx + s * 0.62f, cy + s * 0.48f),
                -45f,
                90f,
                false,
                wavePaint,
            )
            if (highWave) {
                canvas.drawArc(
                    RectF(cx + s * 0.18f, cy - s * 0.78f, cx + s * 0.96f, cy + s * 0.78f),
                    -50f,
                    100f,
                    false,
                    wavePaint,
                )
            }
        }

        drawSpeakerIcon(leftX + iconSize * 0.9f, centerY, highWave = false)
        drawSpeakerIcon(rightX - iconSize * 1.0f, centerY, highWave = true)

        val trackL = leftX + iconSize * 2.5f
        val trackR = rightX - iconSize * 2.6f
        if (trackR > trackL + 16f) {
            val strokeW = 5.4f * barScale
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(66, 255, 255, 255)
                strokeWidth = strokeW
                strokeCap = Paint.Cap.ROUND
            }
            val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(232, 255, 255, 255)
                strokeWidth = strokeW
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(trackL, centerY, trackR, centerY, bgPaint)
            val fillX = trackL + (trackR - trackL) * fillFraction.coerceIn(0.15f, 0.95f)
            canvas.drawLine(trackL, centerY, fillX, centerY, fgPaint)
            canvas.drawCircle(
                fillX,
                centerY,
                5.8f * barScale,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE },
            )
        }
    }

    internal fun drawPosterParticleEffects(
        canvas: Canvas,
        w: Float,
        h: Float,
        cardRimCorners: List<Pair<Float, Float>>,
        effect: PosterParticleEffect,
        accentArgb: Int,
        intensity: Float = 0.85f,
        metaLabel: String = "FERRIC ARCHIVE",
    ) {
        val strength = intensity.coerceIn(0f, 1f)
        if (effect == PosterParticleEffect.NONE || strength <= 0.01f || w <= 1f || h <= 1f) return
        val s = (w / 1080f).coerceIn(0.18f, 2f)
        val accR = Color.red(accentArgb)
        val accG = Color.green(accentArgb)
        val accB = Color.blue(accentArgb)

        when (effect) {
            PosterParticleEffect.NONE -> Unit
            PosterParticleEffect.STARDUST -> drawGalleryMatOverlay(canvas, w, h, s, accR, accG, accB, strength, metaLabel)
            PosterParticleEffect.FILM_GRAIN -> draw35mmFilmOverlay(canvas, w, h, s, strength, metaLabel)
            PosterParticleEffect.LIGHT_LEAKS -> drawWarmHalationOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.PRISM_SHARDS -> drawGlassCausticsOverlay(canvas, w, h, s, cardRimCorners, accR, accG, accB, strength)
            PosterParticleEffect.NEON_BEAMS -> drawAnamorphicFlareOverlay(canvas, w, h, s, cardRimCorners, accR, accG, accB, strength)
            PosterParticleEffect.AURORA_BOKEH -> drawProMistOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.HEARTS -> drawVinylSleeveOverlay(canvas, w, h, s, strength, metaLabel)
            PosterParticleEffect.EMBERS -> drawInstantMountOverlay(canvas, w, h, s, strength, metaLabel)
            PosterParticleEffect.CONFETTI -> drawSwissGridOverlay(canvas, w, h, s, accR, accG, accB, strength, metaLabel)
        }
    }

    /** Museum architectural hairline frame with registration crop marks and micro edition index. */
    private fun drawGalleryMatOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
        metaLabel: String,
    ) {
        val insetX = w * 0.048f
        val insetY = h * 0.036f
        val rect = RectF(insetX, insetY, w - insetX, h - insetY)

        val edgeShade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f,
                h * 0.5f,
                maxOf(w, h) * 0.72f,
                intArrayOf(Color.TRANSPARENT, Color.argb((42f * strength).roundToInt(), 0, 0, 0)),
                floatArrayOf(0.58f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, edgeShade)

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.6f * s).coerceAtLeast(0.8f)
            color = Color.argb((122f * strength).roundToInt().coerceIn(0, 255), 255, 255, 255)
        }
        canvas.drawRect(rect, linePaint)

        val bracketLen = 30f * s
        val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (2.8f * s).coerceAtLeast(1.1f)
            strokeCap = Paint.Cap.SQUARE
            color = Color.argb((215f * strength).roundToInt().coerceIn(0, 255), 255, 255, 255)
        }
        val corners = arrayOf(
            floatArrayOf(rect.left, rect.top, 1f, 1f),
            floatArrayOf(rect.right, rect.top, -1f, 1f),
            floatArrayOf(rect.left, rect.bottom, 1f, -1f),
            floatArrayOf(rect.right, rect.bottom, -1f, -1f),
        )
        for (c in corners) {
            val cx = c[0]
            val cy = c[1]
            val dx = c[2]
            val dy = c[3]
            canvas.drawLine(cx, cy, cx + dx * bracketLen, cy, bracketPaint)
            canvas.drawLine(cx, cy, cx, cy + dy * bracketLen, bracketPaint)
        }

        val midX = w * 0.5f
        val tick = 9f * s
        val accentTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.8f * s).coerceAtLeast(0.8f)
            color = Color.argb((185f * strength).roundToInt().coerceIn(0, 255), (accR + 255) / 2, (accG + 255) / 2, (accB + 255) / 2)
        }
        canvas.drawLine(midX - tick, insetY, midX + tick, insetY, accentTickPaint)
        canvas.drawLine(midX, insetY - tick * 0.7f, midX, insetY + tick * 0.7f, accentTickPaint)

        val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = (18f * s).coerceAtLeast(6.5f)
            letterSpacing = 0.16f
            color = Color.argb((178f * strength).roundToInt().coerceIn(0, 255), 245, 247, 252)
        }
        canvas.drawText(metaLabel.take(22), rect.left + 16f * s, rect.top + 28f * s, monoPaint)
        monoPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("ED. 01", rect.right - 16f * s, rect.top + 28f * s, monoPaint)
    }

    /** Authentic 35mm cinema stock: matte gate borders, sprocket perforations, halation & silver grain. */
    private fun draw35mmFilmOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        strength: Float,
        metaLabel: String,
    ) {
        val railW = w * 0.062f
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((212f * strength).roundToInt().coerceIn(0, 240), 10, 9, 11)
        }
        canvas.drawRect(0f, 0f, railW, h, railPaint)
        canvas.drawRect(w - railW, 0f, w, h, railPaint)

        val innerShadowL = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                railW,
                0f,
                railW + 26f * s,
                0f,
                intArrayOf(Color.argb((108f * strength).roundToInt(), 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(railW, 0f, railW + 26f * s, h, innerShadowL)
        val innerShadowR = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                w - railW,
                0f,
                w - railW - 26f * s,
                0f,
                intArrayOf(Color.argb((108f * strength).roundToInt(), 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(w - railW - 26f * s, 0f, w - railW, h, innerShadowR)

        val holeW = railW * 0.48f
        val holeH = holeW * 1.38f
        val pitch = holeH * 1.92f
        val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((165f * strength).roundToInt().coerceIn(0, 210), 235, 232, 224)
            style = Paint.Style.STROKE
            strokeWidth = (1.5f * s).coerceAtLeast(0.7f)
        }
        val holeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((58f * strength).roundToInt().coerceIn(0, 90), 255, 250, 242)
        }
        var yPos = pitch * 0.42f
        while (yPos + holeH < h - pitch * 0.25f) {
            val lRect = RectF((railW - holeW) * 0.5f, yPos, (railW + holeW) * 0.5f, yPos + holeH)
            val rRect = RectF(w - (railW + holeW) * 0.5f, yPos, w - (railW - holeW) * 0.5f, yPos + holeH)
            val rr = 5f * s
            canvas.drawRoundRect(lRect, rr, rr, holeFill)
            canvas.drawRoundRect(lRect, rr, rr, holePaint)
            canvas.drawRoundRect(rRect, rr, rr, holeFill)
            canvas.drawRoundRect(rRect, rr, rr, holePaint)
            yPos += pitch
        }

        val halation = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                railW,
                h * 0.25f,
                railW + w * 0.16f,
                h * 0.25f,
                intArrayOf(
                    Color.argb((54f * strength).roundToInt(), 255, 92, 42),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(railW, 0f, railW + w * 0.16f, h, halation)

        drawOrganicGrainLayer(canvas, w, h, s, strength * 0.92f)

        val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = (16f * s).coerceAtLeast(6f)
            letterSpacing = 0.14f
            color = Color.argb((198f * strength).roundToInt().coerceIn(0, 235), 255, 178, 86)
        }
        canvas.drawText("36A  400T", railW + 18f * s, 38f * s, codePaint)
        codePaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(metaLabel.take(16), w - railW - 18f * s, 38f * s, codePaint)
    }

    /** Analog darkroom tungsten halation & warm feathered light-burn without garish neon bars. */
    private fun drawWarmHalationOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        val topCornerBurn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.02f,
                h * 0.08f,
                maxOf(w, h) * 0.56f,
                intArrayOf(
                    Color.argb((105f * strength).roundToInt(), 255, 112, 46),
                    Color.argb((56f * strength).roundToInt(), 218, 66, 44),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.38f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, topCornerBurn)

        val rightRimLeak = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 1.02f,
                h * 0.72f,
                maxOf(w, h) * 0.52f,
                intArrayOf(
                    Color.argb((92f * strength).roundToInt(), 255, 158, 84),
                    Color.argb((42f * strength).roundToInt(), (accR + 220) / 2, (accG + 95) / 2, (accB + 70) / 2),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.44f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, rightRimLeak)

        drawOrganicGrainLayer(canvas, w, h, s, strength * 0.60f)
    }

    /** Soft refractive prism caustics & spectral glass dispersion ribbons complementing Liquid Glass. */
    private fun drawGlassCausticsOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        cardRimCorners: List<Pair<Float, Float>>,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        val ribbons = listOf(
            floatArrayOf(w * 0.14f, h * 0.06f, 34f, w * 0.76f, 92f * s),
            floatArrayOf(w * 0.86f, h * 0.88f, -148f, w * 0.70f, 84f * s),
        )
        ribbons.forEach { spec ->
            canvas.withSave {
                translate(spec[0], spec[1])
                rotate(spec[2])
                val len = spec[3]
                val band = spec[4]
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f,
                        -band,
                        0f,
                        band,
                        intArrayOf(
                            Color.TRANSPARENT,
                            Color.argb((44f * strength).roundToInt(), 108, 224, 255),
                            Color.argb((74f * strength).roundToInt(), 255, 255, 255),
                            Color.argb((46f * strength).roundToInt(), (accR + 255) / 2, (accG + 190) / 2, (accB + 255) / 2),
                            Color.argb((36f * strength).roundToInt(), 255, 162, 210),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 0.28f, 0.48f, 0.62f, 0.78f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                drawOval(RectF(-len * 0.35f, -band, len * 0.65f, band), p)
            }
        }

        cardRimCorners.take(3).forEachIndexed { idx, (sx, sy) ->
            val r = (if (idx == 0) 42f else 30f) * s
            val bloom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    sx,
                    sy,
                    r.coerceAtLeast(3f),
                    intArrayOf(
                        Color.argb((165f * strength).roundToInt(), 255, 255, 255),
                        Color.argb((68f * strength).roundToInt(), 145, 232, 255),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(sx, sy, r, bloom)
            val streak = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    sx - r * 1.8f,
                    sy,
                    sx + r * 1.8f,
                    sy,
                    intArrayOf(Color.TRANSPARENT, Color.argb((148f * strength).roundToInt(), 255, 255, 255), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(sx - r * 1.8f, sy - 2.2f * s, sx + r * 1.8f, sy + 2.2f * s, streak)
        }
    }

    /** 2.39:1 Cinema anamorphic optical streak anchored to card highlights + optical lens vignette. */
    private fun drawAnamorphicFlareOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        cardRimCorners: List<Pair<Float, Float>>,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        val vig = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f,
                h * 0.5f,
                maxOf(w, h) * 0.68f,
                intArrayOf(Color.TRANSPARENT, Color.argb((74f * strength).roundToInt(), 4, 8, 18)),
                floatArrayOf(0.46f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, vig)

        val anchor = cardRimCorners.firstOrNull() ?: (w * 0.72f to h * 0.22f)
        val ax = anchor.first.coerceIn(w * 0.12f, w * 0.88f)
        val ay = anchor.second.coerceIn(h * 0.10f, h * 0.86f)

        val streakH = 26f * s
        val wideStreak = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                ay,
                w,
                ay,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb((72f * strength).roundToInt(), 76, 178, 255),
                    Color.argb((148f * strength).roundToInt(), 215, 240, 255),
                    Color.argb((72f * strength).roundToInt(), (accR + 120) / 2, (accG + 190) / 2, 255),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, (ax / w - 0.22f).coerceIn(0.05f, 0.45f), (ax / w).coerceIn(0.10f, 0.90f), (ax / w + 0.22f).coerceIn(0.55f, 0.95f), 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawOval(RectF(-w * 0.08f, ay - streakH, w * 1.08f, ay + streakH), wideStreak)

        val coreH = 3.2f * s
        val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                ax - w * 0.42f,
                ay,
                ax + w * 0.42f,
                ay,
                intArrayOf(Color.TRANSPARENT, Color.argb((212f * strength).roundToInt(), 255, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(ax - w * 0.42f, ay - coreH, ax + w * 0.42f, ay + coreH, corePaint)

        val gx = w - ax
        val gy = h - ay
        val ghostR = 64f * s
        val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                gx,
                gy,
                ghostR.coerceAtLeast(4f),
                intArrayOf(
                    Color.argb((42f * strength).roundToInt(), (accR + 160) / 2, (accG + 205) / 2, 255),
                    Color.argb((24f * strength).roundToInt(), 86, 178, 255),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(gx, gy, ghostR, ghostPaint)
    }

    /** Black Pro-Mist 1/4 diffusion filter: creamy borderless atmospheric light pools & soft mist. */
    private fun drawProMistOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        val pools = listOf(
            floatArrayOf(0.18f, 0.16f, 220f, 0.20f),
            floatArrayOf(0.84f, 0.28f, 240f, 0.16f),
            floatArrayOf(0.20f, 0.80f, 210f, 0.18f),
            floatArrayOf(0.82f, 0.84f, 185f, 0.15f),
        )
        pools.forEachIndexed { idx, spec ->
            val cx = spec[0] * w
            val cy = spec[1] * h
            val r = spec[2] * s
            val a = (spec[3] * strength * 255f).roundToInt().coerceIn(0, 120)
            val cr = if (idx % 2 == 0) (accR + 255) / 2 else 255
            val cg = if (idx % 2 == 0) (accG + 240) / 2 else 244
            val cb = if (idx % 2 == 0) (accB + 255) / 2 else 235
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx,
                    cy,
                    r.coerceAtLeast(4f),
                    intArrayOf(Color.argb(a, cr, cg, cb), Color.argb(a / 3, cr, cg, cb), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, r, paint)
        }
        val mist = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                h,
                intArrayOf(
                    Color.argb((34f * strength).roundToInt(), 255, 248, 242),
                    Color.TRANSPARENT,
                    Color.argb((28f * strength).roundToInt(), (accR + 220) / 2, (accG + 220) / 2, 255),
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, mist)
    }

    /** Pressed 12" LP record sleeve: circular embossed ring-wear, spine crease & fine paper tooth. */
    private fun drawVinylSleeveOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        strength: Float,
        metaLabel: String,
    ) {
        val cx = w * 0.5f
        val cy = h * 0.5f
        val ringR = minOf(w, h) * 0.445f

        val ringGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 28f * s
            shader = RadialGradient(
                cx,
                cy,
                (ringR + 18f * s).coerceAtLeast(10f),
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb((42f * strength).roundToInt(), 255, 248, 236),
                    Color.argb((26f * strength).roundToInt(), 255, 255, 255),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0.84f, 0.92f, 0.96f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, ringR, ringGlow)

        val spineX = w * 0.045f
        val spineShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                spineX - 8f * s,
                0f,
                spineX + 18f * s,
                0f,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb((84f * strength).roundToInt(), 0, 0, 0),
                    Color.argb((48f * strength).roundToInt(), 255, 250, 242),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.42f, 0.54f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(spineX - 8f * s, 0f, spineX + 18f * s, h, spineShadow)

        drawOrganicGrainLayer(canvas, w, h, s, strength * 0.52f)

        val stampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = (17f * s).coerceAtLeast(6.5f)
            letterSpacing = 0.15f
            textAlign = Paint.Align.RIGHT
            color = Color.argb((170f * strength).roundToInt().coerceIn(0, 220), 248, 245, 238)
        }
        canvas.drawText("STEREO · 33⅓ RPM", w - 34f * s, 48f * s, stampPaint)
        stampPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(metaLabel.take(20), spineX + 26f * s, 48f * s, stampPaint)
    }

    /** Architectural obsidian instant-film mount with recessed inner well bevel and clean plate margin. */
    private fun drawInstantMountOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        strength: Float,
        metaLabel: String,
    ) {
        val side = w * 0.048f
        val top = w * 0.052f
        val bottom = (h * 0.088f).coerceAtLeast(side * 1.8f)
        val mountAlpha = (218f * strength).roundToInt().coerceIn(0, 238)
        val mountPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(mountAlpha, 16, 17, 22)
        }
        canvas.drawRect(0f, 0f, w, top, mountPaint)
        canvas.drawRect(0f, h - bottom, w, h, mountPaint)
        canvas.drawRect(0f, top, side, h - bottom, mountPaint)
        canvas.drawRect(w - side, top, w, h - bottom, mountPaint)

        val well = RectF(side, top, w - side, h - bottom)
        val bevel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (2.0f * s).coerceAtLeast(0.9f)
            color = Color.argb((118f * strength).roundToInt().coerceIn(0, 180), 255, 255, 255)
        }
        canvas.drawRect(well, bevel)

        val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = (18f * s).coerceAtLeast(6.5f)
            letterSpacing = 0.16f
            color = Color.argb((162f * strength).roundToInt().coerceIn(0, 215), 220, 224, 234)
        }
        canvas.drawText(metaLabel.take(24), side + 4f * s, h - bottom * 0.42f, captionPaint)
        captionPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("NO. 01", w - side - 4f * s, h - bottom * 0.42f, captionPaint)
    }

    /** Teenage-Engineering / Swiss architectural precision grid with micro calibration ruler ticks. */
    private fun drawSwissGridOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
        metaLabel: String,
    ) {
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.1f * s).coerceAtLeast(0.6f)
            color = Color.argb((42f * strength).roundToInt().coerceIn(0, 90), 255, 255, 255)
        }
        val cols = 4
        val rows = if (h > w * 1.2f) 6 else 4
        for (c in 1 until cols) {
            val x = w * (c.toFloat() / cols)
            canvas.drawLine(x, 0f, x, h, gridPaint)
        }
        for (r in 1 until rows) {
            val y = h * (r.toFloat() / rows)
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.6f * s).coerceAtLeast(0.8f)
            color = Color.argb((140f * strength).roundToInt().coerceIn(0, 200), 255, 255, 255)
        }
        val arm = 8f * s
        for (c in 1 until cols) {
            val x = w * (c.toFloat() / cols)
            for (r in 1 until rows) {
                val y = h * (r.toFloat() / rows)
                canvas.drawLine(x - arm, y, x + arm, y, crossPaint)
                canvas.drawLine(x, y - arm, x, y + arm, crossPaint)
            }
        }

        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.5f * s).coerceAtLeast(0.75f)
            color = Color.argb((125f * strength).roundToInt().coerceIn(0, 185), 255, 255, 255)
        }
        val accentTick = Paint(tickPaint).apply {
            strokeWidth = (2.4f * s).coerceAtLeast(1f)
            color = Color.argb((210f * strength).roundToInt().coerceIn(0, 240), accR, accG, accB)
        }
        val steps = 20
        for (i in 1 until steps) {
            val y = h * (i.toFloat() / steps)
            val isMajor = i == steps / 2 || i % 5 == 0
            val len = (if (isMajor) 18f else 9f) * s
            canvas.drawLine(14f * s, y, 14f * s + len, y, if (i == steps / 2) accentTick else tickPaint)
            canvas.drawLine(w - 14f * s - len, y, w - 14f * s, y, if (i == steps / 2) accentTick else tickPaint)
        }

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = (16f * s).coerceAtLeast(6f)
            letterSpacing = 0.16f
            color = Color.argb((168f * strength).roundToInt().coerceIn(0, 220), 245, 248, 255)
        }
        canvas.drawText("SYS // ${metaLabel.take(18)}", 34f * s, 38f * s, labelPaint)
    }

    private fun drawOrganicGrainLayer(canvas: Canvas, w: Float, h: Float, s: Float, strength: Float) {
        val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        var seed = 0x5F3759DF
        val count = 420
        for (i in 0 until count) {
            seed = seed * 1664525 + 1013904223
            val rx = ((seed ushr 16) and 0x7FFF) / 32767f
            seed = seed * 1664525 + 1013904223
            val ry = ((seed ushr 16) and 0x7FFF) / 32767f
            seed = seed * 1664525 + 1013904223
            val v = (seed ushr 16) and 0xFF
            val gx = rx * w
            val gy = ry * h
            val gr = (0.95f + (v % 4) * 0.26f) * s
            val a = ((20 + (v % 26)) * strength).roundToInt().coerceIn(0, 72)
            grainPaint.color = if ((v and 1) == 0) {
                Color.argb(a, 248, 242, 232)
            } else {
                Color.argb(a, 14, 12, 10)
            }
            canvas.drawCircle(gx, gy, gr, grainPaint)
        }
    }

    internal fun drawShareBackdrop(
        canvas: Canvas,
        w: Int,
        h: Int,
        style: ShareCardStyle,
        shade: CoverShadeColors,
        backdropBitmap: Bitmap?,
        hasCustomBackground: Boolean,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val orb1 = shade.orb1.toArgb()
        val accent = shade.accent.toArgb()

        when (style) {
            ShareCardStyle.AMOLED -> {
                canvas.drawColor(Color.BLACK)
            }
            ShareCardStyle.LIQUID_GLASS, ShareCardStyle.FROSTED -> {
                if (backdropBitmap != null) {
                    drawCenterCroppedBitmap(
                        canvas = canvas,
                        bmp = backdropBitmap,
                        w = w,
                        h = h,
                        offsetX = bgOffsetX,
                        offsetY = bgOffsetY,
                        bgScale = bgScale,
                    )
                } else {
                    canvas.drawColor(Color.rgb(10, 13, 22))
                    val radPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            w * 0.45f,
                            h * 0.35f,
                            maxOf(w, h) * 0.72f,
                            intArrayOf(
                                Color.argb(185, Color.red(accent), Color.green(accent), Color.blue(accent)),
                                Color.argb(215, Color.red(orb1), Color.green(orb1), Color.blue(orb1)),
                                Color.rgb(10, 13, 22),
                            ),
                            floatArrayOf(0f, 0.52f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), radPaint)
                }
                bgPaint.shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    h.toFloat(),
                    intArrayOf(
                        Color.argb(30, 0, 0, 0),
                        Color.argb(10, 0, 0, 0),
                        Color.argb(78, 0, 0, 0),
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
            }
            ShareCardStyle.ADAPTIVE_GRADIENT -> {
                bgPaint.shader = LinearGradient(
                    0f,
                    0f,
                    w.toFloat(),
                    h.toFloat(),
                    intArrayOf(accent, orb1, Color.rgb(10, 10, 14)),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
                if (hasCustomBackground && backdropBitmap != null) {
                    drawCenterCroppedBitmap(
                        canvas = canvas,
                        bmp = backdropBitmap,
                        w = w,
                        h = h,
                        offsetX = bgOffsetX,
                        offsetY = bgOffsetY,
                        bgScale = bgScale,
                    )
                    val washPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            0f,
                            0f,
                            0f,
                            h.toFloat(),
                            intArrayOf(
                                Color.argb(62, Color.red(accent), Color.green(accent), Color.blue(accent)),
                                Color.argb(42, 0, 0, 0),
                                Color.argb(145, 10, 11, 16),
                            ),
                            floatArrayOf(0f, 0.45f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), washPaint)
                }
            }
        }
    }

    internal fun drawShareCardShell(
        canvas: Canvas,
        cardRect: RectF,
        corner: Float,
        style: ShareCardStyle,
        backdropBmp: Bitmap?,
        shade: CoverShadeColors,
        sharpDiagonals: Boolean = false,
    ) {
        val isGlass = style == ShareCardStyle.LIQUID_GLASS || style == ShareCardStyle.FROSTED
        val isFrosted = style == ShareCardStyle.FROSTED
        val cardPath = Path().apply {
            addRoundRect(cardRect, corner, corner, Path.Direction.CW)
        }
        if (isGlass) {
            val shadowRect = RectF(cardRect).apply { offset(0f, 16f) }
            val dropShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(118, 0, 0, 0)
                maskFilter = BlurMaskFilter(38f, BlurMaskFilter.Blur.NORMAL)
            }
            canvas.drawRoundRect(shadowRect, corner, corner, dropShadowPaint)
        }

        if (backdropBmp != null && isGlass) {
            val glassCardBmp = buildLiquidGlassCardBitmap(
                backdropBmp = backdropBmp,
                cardRect = cardRect,
                cornerRadius = corner,
                glassTintArgb = shade.glassTint.toArgb(),
                sharpDiagonals = sharpDiagonals,
                blurRadius = if (isFrosted) 14 else 6,
                frosted = isFrosted,
            )
            canvas.withSave {
                clipPath(cardPath)
                drawBitmap(glassCardBmp, null, cardRect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
            glassCardBmp.recycle()
        } else {
            val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = when (style) {
                    ShareCardStyle.AMOLED -> Color.argb(255, 12, 13, 17)
                    ShareCardStyle.LIQUID_GLASS -> Color.argb(176, 18, 22, 34)
                    ShareCardStyle.FROSTED -> Color.argb(208, 26, 30, 42)
                    ShareCardStyle.ADAPTIVE_GRADIENT -> Color.argb(136, 10, 11, 17)
                }
            }
            canvas.drawRoundRect(cardRect, corner, corner, cardFill)
        }

        drawCardSpecBorder(canvas, cardRect, corner, isLiquid = isGlass, style = style)
    }

    private fun drawCardSpecBorder(
        canvas: Canvas,
        cardRect: RectF,
        corner: Float,
        isLiquid: Boolean,
        style: ShareCardStyle,
    ) {
        val cardBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = if (isLiquid) 3.6f else 2.5f
            if (isLiquid) {
                shader = LinearGradient(
                    cardRect.left,
                    cardRect.top,
                    cardRect.right,
                    cardRect.bottom,
                    intArrayOf(
                        Color.argb(212, 255, 255, 255),
                        Color.argb(74, 255, 255, 255),
                        Color.argb(38, 255, 255, 255),
                        Color.argb(68, 235, 242, 255),
                        Color.argb(122, 235, 242, 255),
                    ),
                    floatArrayOf(0f, 0.25f, 0.52f, 0.78f, 1f),
                    Shader.TileMode.CLAMP,
                )
            } else {
                color = Color.argb(if (style == ShareCardStyle.AMOLED) 45 else 92, 255, 255, 255)
            }
        }
        canvas.drawRoundRect(cardRect, corner, corner, cardBorder)
    }

    internal fun drawOutsideWatermark(
        context: Context,
        canvas: Canvas,
        w: Int,
        wmCenterY: Float,
        scale: Float = 1f,
    ) {
        val wmColor = Color.argb(232, 255, 255, 255)
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = wmColor
            textSize = 27f * scale
            letterSpacing = 0.22f
            textAlign = Paint.Align.LEFT
            this.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setShadowLayer(7f * scale, 0f, 2f * scale, Color.argb(165, 0, 0, 0))
        }
        val label = "FERRIC"
        val textW = brandPaint.measureText(label)
        val iconSize = (36f * scale).roundToInt()
        val gap = 14f * scale
        val totalW = iconSize + gap + textW
        val startX = (w - totalW) * 0.5f

        ContextCompat.getDrawable(context, R.drawable.ic_ferric_mark_outline)?.mutate()?.let { iconDrawable ->
            val ix = startX.roundToInt()
            val iy = (wmCenterY - iconSize * 0.5f).roundToInt()
            val wrapped = DrawableCompat.wrap(iconDrawable)
            DrawableCompat.setTint(wrapped, Color.argb(145, 0, 0, 0))
            wrapped.setBounds(ix, iy + 2, ix + iconSize, iy + iconSize + 2)
            wrapped.draw(canvas)

            DrawableCompat.setTint(wrapped, wmColor)
            wrapped.setBounds(ix, iy, ix + iconSize, iy + iconSize)
            wrapped.draw(canvas)
        }

        val fm = brandPaint.fontMetrics
        val baselineY = wmCenterY - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, startX + iconSize + gap, baselineY, brandPaint)
    }

    private fun buildVibratedGaussianCrop(
        src: Bitmap,
        radius: Int = 6,
        saturation: Float = 1.55f,
    ): Bitmap {
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val bw = (w * 0.25f).roundToInt().coerceAtLeast(12)
        val bh = (h * 0.25f).roundToInt().coerceAtLeast(12)

        val small = createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val smallCanvas = Canvas(small)
        val satMatrix = ColorMatrix().apply { setSaturation(saturation) }
        val satPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(satMatrix)
        }
        smallCanvas.drawBitmap(src, null, RectF(0f, 0f, bw.toFloat(), bh.toFloat()), satPaint)

        val count = bw * bh
        val pxA = IntArray(count)
        val pxB = IntArray(count)
        small.getPixels(pxA, 0, bw, 0, 0, bw, bh)

        val sigma = max(1.0f, radius * 0.55f)
        val weights = FloatArray(radius * 2 + 1)
        var wSum = 0f
        for (i in -radius..radius) {
            val wgt = kotlin.math.exp(-(i * i) / (2f * sigma * sigma))
            weights[i + radius] = wgt
            wSum += wgt
        }
        for (i in weights.indices) weights[i] /= wSum

        for (y in 0 until bh) {
            val rowOff = y * bw
            for (x in 0 until bw) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (k in -radius..radius) {
                    val sx = (x + k).coerceIn(0, bw - 1)
                    val c = pxA[rowOff + sx]
                    val wt = weights[k + radius]
                    r += ((c ushr 16) and 0xFF) * wt
                    g += ((c ushr 8) and 0xFF) * wt
                    b += (c and 0xFF) * wt
                }
                pxB[rowOff + x] = (0xFF shl 24) or
                    (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or
                    b.roundToInt().coerceIn(0, 255)
            }
        }
        for (y in 0 until bh) {
            val rowOff = y * bw
            for (x in 0 until bw) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (k in -radius..radius) {
                    val sy = (y + k).coerceIn(0, bh - 1)
                    val c = pxB[sy * bw + x]
                    val wt = weights[k + radius]
                    r += ((c ushr 16) and 0xFF) * wt
                    g += ((c ushr 8) and 0xFF) * wt
                    b += (c and 0xFF) * wt
                }
                pxA[rowOff + x] = (0xFF shl 24) or
                    (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or
                    b.roundToInt().coerceIn(0, 255)
            }
        }
        small.setPixels(pxA, 0, bw, 0, 0, bw, bh)
        val smooth = Bitmap.createScaledBitmap(small, w, h, true)
        if (smooth !== small) small.recycle()
        return smooth
    }

    internal fun buildLiquidGlassCardBitmap(
        backdropBmp: Bitmap,
        cardRect: RectF,
        cornerRadius: Float,
        glassTintArgb: Int,
        sharpDiagonals: Boolean = false,
        blurRadius: Int = 5,
        frosted: Boolean = false,
    ): Bitmap {
        val margin = 144
        val cropL = (cardRect.left - margin).roundToInt().coerceIn(0, backdropBmp.width - 2)
        val cropT = (cardRect.top - margin).roundToInt().coerceIn(0, backdropBmp.height - 2)
        val cropR = (cardRect.right + margin).roundToInt().coerceIn(cropL + 2, backdropBmp.width)
        val cropB = (cardRect.bottom + margin).roundToInt().coerceIn(cropT + 2, backdropBmp.height)
        val srcW = (cropR - cropL).coerceAtLeast(2)
        val srcH = (cropB - cropT).coerceAtLeast(2)

        val rawCrop = Bitmap.createBitmap(backdropBmp, cropL, cropT, srcW, srcH)
        val blurredCrop = buildVibratedGaussianCrop(
            rawCrop,
            radius = blurRadius,
            saturation = if (frosted) 1.32f else 1.56f,
        )
        rawCrop.recycle()

        val cardW = cardRect.width().roundToInt().coerceAtLeast(4)
        val cardH = cardRect.height().roundToInt().coerceAtLeast(4)
        val offX = cardRect.left - cropL
        val offY = cardRect.top - cropT

        val srcPixels = IntArray(srcW * srcH)
        blurredCrop.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
        blurredCrop.recycle()

        val outPixels = IntArray(cardW * cardH)
        val halfW = (cardW * 0.5f).coerceAtLeast(1f)
        val halfH = (cardH * 0.5f).coerceAtLeast(1f)
        val minHalf = min(halfW, halfH)
        val r = min(cornerRadius, minHalf)
        val innerBoxW = (halfW - r).coerceAtLeast(0f)
        val innerBoxH = (halfH - r).coerceAtLeast(0f)
        val gradR = min(r * 1.25f, minHalf)
        val gradBoxW = (halfW - gradR).coerceAtLeast(0f)
        val gradBoxH = (halfH - gradR).coerceAtLeast(0f)
        // 1:1 optical match with Home-Pill AGSL REFRACTION_DISPERSION_AGSL (70% smooth convex dome + 30% meniscus rim)
        val refractionHeight = min(cardW * 0.088f, minHalf * 0.62f).coerceIn(28f, 84f)
        val refractionAmount = (if (frosted) 0.42f else 1.0f) * min(cardW * 0.075f, minHalf * 0.56f).coerceIn(24f, 68f)
        val dispersion = if (frosted) 0.25f else 0.85f
        val circleMaxC = 0.945f
        val circleNorm = 1f - sqrt(1f - circleMaxC * circleMaxC)
        val invHalfW = 1f / halfW
        val invHalfH = 1f / halfH
        val maxSrcX = (srcW - 2).coerceAtLeast(0)
        val maxSrcY = (srcH - 2).coerceAtLeast(0)
        val boxRatio = if (sharpDiagonals) 0f else ((minHalf - r) / max(minHalf * 0.35f, 1f)).coerceIn(0f, 1f)
        val smoothBand = max(minHalf * 0.55f, 36f)
        val domeScaleX = (if (frosted) 0.032f else 0.068f) * min(halfW, 420f) / halfW
        val domeScaleY = (if (frosted) 0.11f else 0.24f) * min(halfH, 110f) / halfH

        fun sampleBilinear(fx: Float, fy: Float): Int {
            val sx = fx.coerceIn(0f, maxSrcX.toFloat())
            val sy = fy.coerceIn(0f, maxSrcY.toFloat())
            val x0 = sx.toInt()
            val y0 = sy.toInt()
            val tx = sx - x0
            val ty = sy - y0
            val idx0 = y0 * srcW + x0
            val idx1 = idx0 + srcW
            val c00 = srcPixels[idx0]
            val c10 = srcPixels[idx0 + 1]
            val c01 = srcPixels[idx1]
            val c11 = srcPixels[idx1 + 1]
            val w00 = (1f - tx) * (1f - ty)
            val w10 = tx * (1f - ty)
            val w01 = (1f - tx) * ty
            val w11 = tx * ty
            val rr = (((c00 ushr 16) and 0xFF) * w00 + ((c10 ushr 16) and 0xFF) * w10 + ((c01 ushr 16) and 0xFF) * w01 + ((c11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
            val gg = (((c00 ushr 8) and 0xFF) * w00 + ((c10 ushr 8) and 0xFF) * w10 + ((c01 ushr 8) and 0xFF) * w01 + ((c11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
            val bb = ((c00 and 0xFF) * w00 + (c10 and 0xFF) * w10 + (c01 and 0xFF) * w01 + (c11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)
            return (rr shl 16) or (gg shl 8) or bb
        }

        val anchorA = if (frosted) 0.34f else 0.16f
        val anchorR = (0.04f + (Color.red(glassTintArgb) / 255f) * 0.12f) * 255f
        val anchorG = (0.06f + (Color.green(glassTintArgb) / 255f) * 0.12f) * 255f
        val anchorB = (0.10f + (Color.blue(glassTintArgb) / 255f) * 0.12f) * 255f
        val frostA = if (frosted) 0.14f else 0.045f

        for (py in 0 until cardH) {
            val cy = py - halfH
            val ay = abs(cy)
            val aspectY = cy * invHalfH
            val tY = py.toFloat() / cardH.toFloat()
            val sheenA = when {
                tY < 0.32f -> (if (frosted) 0.12f else 0.17f) * (1f - tY / 0.32f)
                tY > 0.76f -> (if (frosted) 0.05f else 0.07f) * ((tY - 0.76f) / 0.24f)
                else -> 0f
            }
            val rowOut = py * cardW

            for (px in 0 until cardW) {
                val cx = px - halfW
                val ax = abs(cx)
                val qx = ax - innerBoxW
                val qy = ay - innerBoxH
                val sd = if (qx > 0f || qy > 0f) {
                    (hypot(max(qx, 0f), max(qy, 0f)) - r).coerceAtMost(0f)
                } else {
                    (max(qx, qy) - r).coerceAtMost(0f)
                }
                val distIn = -sd
                val u = (distIn / minHalf).coerceIn(0f, 1f)
                val edgeT = (1f - (distIn / refractionHeight)).coerceIn(0f, 1f)
                val aspectX = cx * invHalfW
                val ellipseR = hypot(aspectX, aspectY).coerceIn(0f, 1f)
                val s = (1f - u) + (ellipseR - (1f - u)) * (boxRatio * (1f - edgeT))
                val fullSurfaceCurve = kotlin.math.sin(s * (PI.toFloat() * 0.5f))
                val c = edgeT * circleMaxC
                val rimCurve = (1f - sqrt(1f - c * c)) / circleNorm
                val combinedCurve = fullSurfaceCurve * 0.70f + rimCurve * 0.30f

                val gqx = ax - gradBoxW
                val gqy = ay - gradBoxH
                val gbx: Float
                val gby: Float
                if (gqx >= 0f || gqy >= 0f) {
                    val mx = max(gqx, 0f) + 1e-4f
                    val my = max(gqy, 0f) + 1e-4f
                    val gl = hypot(mx, my)
                    gbx = (if (cx >= 0f) 1f else -1f) * (mx / gl)
                    gby = (if (cy >= 0f) 1f else -1f) * (my / gl)
                } else if (sharpDiagonals) {
                    val stepG = if (gqy <= gqx) 1f else 0f
                    gbx = (if (cx >= 0f) 1f else -1f) * stepG
                    gby = (if (cy >= 0f) 1f else -1f) * (1f - stepG)
                } else {
                    val normDiff = ((gqx - gqy + smoothBand) / (2f * smoothBand)).coerceIn(0f, 1f)
                    val wSmooth = normDiff * normDiff * (3f - 2f * normDiff)
                    val gl = hypot(wSmooth + 1e-4f, (1f - wSmooth) + 1e-4f)
                    gbx = (if (cx >= 0f) 1f else -1f) * (wSmooth / gl)
                    gby = (if (cy >= 0f) 1f else -1f) * ((1f - wSmooth) / gl)
                }

                val radialLen = hypot(aspectX, aspectY)
                val rx = if (radialLen > 1e-3f) aspectX / radialLen else 0f
                val ry = if (radialLen > 1e-3f) aspectY / radialLen else 0f
                val pillWeight = 0.28f * (1f - 0.35f * u)
                val pillX = gbx + rx * pillWeight
                val pillY = gby + ry * pillWeight
                val pillLen = hypot(pillX, pillY).coerceAtLeast(1e-4f)
                val gx: Float
                val gy: Float
                if (boxRatio <= 0.001f) {
                    gx = pillX / pillLen
                    gy = pillY / pillLen
                } else {
                    val boxMix = (0.88f * (1f - edgeT * 0.65f)).coerceIn(0f, 1f)
                    val boxX = gbx + (rx - gbx) * boxMix
                    val boxY = gby + (ry - gby) * boxMix
                    val boxLen = hypot(boxX, boxY).coerceAtLeast(1e-4f)
                    val mx = (pillX / pillLen) + ((boxX / boxLen) - (pillX / pillLen)) * boxRatio
                    val my = (pillY / pillLen) + ((boxY / boxLen) - (pillY / pillLen)) * boxRatio
                    val mLen = hypot(mx, my).coerceAtLeast(1e-4f)
                    gx = mx / mLen
                    gy = my / mLen
                }

                val barrelX = cx * (domeScaleX * (0.45f + 0.55f * u))
                val barrelY = cy * (domeScaleY * (0.35f + 0.65f * u))
                val bend = combinedCurve * refractionAmount
                val refX = (px + offX) - (barrelX + gx * bend)
                val refY = (py + offY) - (barrelY + gy * bend)

                val cornerBias = 0.36f + 0.64f * (abs(aspectX) * abs(aspectY) * 1.35f).coerceIn(0f, 1f)
                val dispStrength = dispersion * (0.32f * fullSurfaceCurve + 0.68f * rimCurve * cornerBias)
                val dispMag = (dispStrength * (refractionAmount * 0.16f + 3.2f)).coerceAtMost(8.2f)
                val chX = gx * dispMag
                val chY = gy * dispMag

                val greenSample = sampleBilinear(refX, refY)
                val redSample = sampleBilinear(refX + chX, refY + chY)
                val blueSample = sampleBilinear(refX - chX, refY - chY)

                var red = ((redSample ushr 16) and 0xFF).toFloat()
                var green = ((greenSample ushr 8) and 0xFF).toFloat()
                var blue = (blueSample and 0xFF).toFloat()

                red = red * (1f - anchorA) + anchorR * anchorA
                green = green * (1f - anchorA) + anchorG * anchorA
                blue = blue * (1f - anchorA) + anchorB * anchorA

                red = red * (1f - frostA) + 248f * frostA
                green = green * (1f - frostA) + 250f * frostA
                blue = blue * (1f - frostA) + 255f * frostA

                if (sheenA > 0f) {
                    red += (255f - red) * sheenA
                    green += (255f - green) * sheenA
                    blue += (255f - blue) * sheenA
                }

                if (edgeT > 0.42f && !frosted) {
                    val lightDot = (-gx * 0.7071f - gy * 0.7071f).coerceAtLeast(0f)
                    val rimGlint = ((edgeT - 0.42f) / 0.58f) * lightDot * 0.16f
                    red += (255f - red) * rimGlint
                    green += (255f - green) * rimGlint
                    blue += (255f - blue) * rimGlint
                }

                val ri = red.roundToInt().coerceIn(0, 255)
                val gi = green.roundToInt().coerceIn(0, 255)
                val bi = blue.roundToInt().coerceIn(0, 255)
                outPixels[rowOut + px] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        }

        return Bitmap.createBitmap(outPixels, cardW, cardH, Bitmap.Config.ARGB_8888)
    }

    private fun drawCard(
        context: Context,
        canvas: Canvas,
        w: Int,
        h: Int,
        track: FfiTrack,
        lines: List<String>,
        style: ShareCardStyle,
        shade: CoverShadeColors,
        artBitmap: Bitmap?,
        backdropBitmap: Bitmap?,
        hasCustomBackground: Boolean,
        showWatermark: Boolean,
        typeface: Typeface,
        showPlayback: Boolean = true,
        positionMs: Long = 0L,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
        cardScale: Float = 1f,
        frameOverlay: PosterParticleEffect = PosterParticleEffect.NONE,
        overlayIntensity: Float = 0.85f,
        centerAlignLyrics: Boolean = false,
    ) {
        val accent = shade.accent.toArgb()
        val isLiquid = style == ShareCardStyle.LIQUID_GLASS || style == ShareCardStyle.FROSTED
        val backdropBmp = if (isLiquid) {
            createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } else {
            null
        }
        val bgCanvas = backdropBmp?.let { Canvas(it) } ?: canvas
        drawShareBackdrop(
            canvas = bgCanvas,
            w = w,
            h = h,
            style = style,
            shade = shade,
            backdropBitmap = backdropBitmap,
            hasCustomBackground = hasCustomBackground,
            bgOffsetX = bgOffsetX,
            bgOffsetY = bgOffsetY,
            bgScale = bgScale,
        )
        if (backdropBmp != null) {
            canvas.drawBitmap(backdropBmp, 0f, 0f, null)
        }

        val isStory = h > w
        // Narrower horizontal card width + taller portrait floor so Photo cards look sleek & elongated
        val pad = if (isStory) 92f else 156f
        val cardLeft = pad
        val cardRight = w - pad
        val innerX = cardLeft + if (isStory) 56f else 48f
        val innerW = (cardRight - cardLeft - (if (isStory) 112f else 96f)).toInt().coerceAtLeast(220)
        val artSize = if (isStory) 132f else 112f
        val textStartX = innerX + artSize + 28f
        val headerW = (cardRight - (if (isStory) 56f else 48f) - textStartX).toInt().coerceAtLeast(160)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = if (isStory) 40f else 34f
            this.typeface = typeface
            if (isLiquid) setShadowLayer(6f, 0f, 2f, Color.argb(130, 0, 0, 0))
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 224, 229, 240)
            textSize = if (isStory) 30f else 26f
            this.typeface = Typeface.create(typeface, Typeface.NORMAL)
            if (isLiquid) setShadowLayer(5f, 0f, 1.5f, Color.argb(120, 0, 0, 0))
        }
        val titleLayout = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titlePaint, headerW)
            .setMaxLines(2)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
        val artistLayout = StaticLayout.Builder.obtain(track.artist, 0, track.artist.length, artistPaint, headerW)
            .setMaxLines(1)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()

        val bodyText = if (lines.isEmpty()) {
            "\"${track.title}\"\n${track.artist}"
        } else {
            lines.take(5).joinToString("\n\n")
        }
        val headerHeight = maxOf(artSize, (titleLayout.height + artistLayout.height + 16f))
        val footerReservedH = if (showPlayback) (if (isStory) 248f else 210f) else 54f
        val minH = if (isStory) 1180f else (if (showWatermark) 820f else 870f)
        val maxCardH = when {
            isStory -> h - 300f
            showWatermark -> h - 160f
            else -> h - 104f
        }
        var lyricSize = if (isStory) 48f else 39f
        var lyricsLayout: StaticLayout
        while (true) {
            val lyricsPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = lyricSize
                this.typeface = typeface
                if (isLiquid) setShadowLayer(7f, 0f, 2.5f, Color.argb(138, 0, 0, 0))
            }
            lyricsLayout = StaticLayout.Builder.obtain(bodyText, 0, bodyText.length, lyricsPaint, innerW)
                .setAlignment(if (centerAlignLyrics) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(8f, 1.08f)
                .build()
            val candidateH = 56f + headerHeight + 48f + lyricsLayout.height + footerReservedH
            if (candidateH <= maxCardH || lyricSize <= 22f) break
            lyricSize *= 0.88f
        }
        val contentHeight = 56f + headerHeight + 48f + lyricsLayout.height + footerReservedH
        val cardH = contentHeight.coerceIn(minH, maxCardH)
        val cardTop = when {
            isStory && showWatermark -> ((h - cardH) * 0.5f - 22f).coerceAtLeast(80f)
            !isStory && showWatermark -> ((h - 90f - cardH) * 0.5f + 8f).coerceAtLeast(36f)
            else -> (h - cardH) * 0.5f
        }
        val cardBottom = cardTop + cardH
        val effCardScale = cardScale.coerceIn(0.65f, 1.05f)
        val rawCenterX = (cardLeft + cardRight) * 0.5f
        val rawCenterY = (cardTop + cardBottom) * 0.5f
        val halfScaledW = (cardRight - cardLeft) * 0.5f * effCardScale
        val halfScaledH = (cardBottom - cardTop) * 0.5f * effCardScale
        val scaledCardRect = RectF(
            rawCenterX - halfScaledW,
            rawCenterY - halfScaledH,
            rawCenterX + halfScaledW,
            rawCenterY + halfScaledH,
        )
        val corner = (if (isLiquid) 72f else 48f) * effCardScale

        drawShareCardShell(
            canvas = canvas,
            cardRect = scaledCardRect,
            corner = corner,
            style = style,
            backdropBmp = backdropBmp,
            shade = shade,
            sharpDiagonals = false,
        )
        backdropBmp?.recycle()

        canvas.withSave {
            if (effCardScale != 1f) {
                scale(effCardScale, effCardScale, rawCenterX, rawCenterY)
            }
            val headerY = cardTop + 54f
            val artRect = RectF(innerX, headerY, innerX + artSize, headerY + artSize)
            drawRoundedArtwork(this, artRect, 24f, artBitmap, accent)

            withTranslation(textStartX, headerY + 8f) {
                titleLayout.draw(this)
            }
            withTranslation(textStartX, headerY + 14f + titleLayout.height) {
                artistLayout.draw(this)
            }

            val lyricsTopBound = headerY + headerHeight + 38f
            val lyricsBotBound = cardBottom - footerReservedH - 12f
            val availLyricsH = (lyricsBotBound - lyricsTopBound).coerceAtLeast(lyricsLayout.height.toFloat())
            val lyricsDrawY = lyricsTopBound + ((availLyricsH - lyricsLayout.height) * 0.45f).coerceAtLeast(0f)
            withTranslation(innerX, lyricsDrawY) {
                lyricsLayout.draw(this)
            }

            if (showPlayback) {
                val durMs = track.durationMs.toLong().coerceAtLeast(positionMs).coerceAtLeast(180_000L)
                val effPos = if (positionMs > 0L) positionMs.coerceIn(0L, durMs) else (durMs * 0.38f).toLong()
                val frac = (effPos.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
                val rightX = cardRight - if (isStory) 56f else 48f
                val barY = cardBottom - if (isStory) 196f else 166f
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(75, 255, 255, 255)
                    strokeWidth = if (isStory) 9f else 7.5f
                    strokeCap = Paint.Cap.ROUND
                }
                val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(245, 255, 255, 255)
                    strokeWidth = if (isStory) 9f else 7.5f
                    strokeCap = Paint.Cap.ROUND
                }
                drawLine(innerX, barY, rightX, barY, bgPaint)
                val fillX = innerX + (rightX - innerX) * frac
                drawLine(innerX, barY, fillX, barY, fgPaint)
                drawCircle(fillX, barY, if (isStory) 10.5f else 9f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })

                val tsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(205, 232, 236, 245)
                    textSize = if (isStory) 27f else 23f
                    this.typeface = Typeface.create(typeface, Typeface.NORMAL)
                }
                fun fmtMmSs(ms: Long): String {
                    val sec = (ms / 1_000L).coerceAtLeast(0L)
                    return String.format(java.util.Locale.US, "%d:%02d", sec / 60L, sec % 60L)
                }
                drawText(fmtMmSs(effPos), innerX, barY + (if (isStory) 36f else 30f), tsPaint)
                tsPaint.textAlign = Paint.Align.RIGHT
                drawText("-${fmtMmSs((durMs - effPos).coerceAtLeast(0L))}", rightX, barY + (if (isStory) 36f else 30f), tsPaint)

                drawTransportGlyphs(
                    canvas = this,
                    centerX = (cardLeft + cardRight) * 0.5f,
                    centerY = cardBottom - (if (isStory) 114f else 96f),
                    spacing = if (isStory) 148f else 124f,
                    buttonScale = if (isStory) 1.48f else 1.24f,
                )

                drawVolumeBar(
                    canvas = this,
                    leftX = innerX,
                    rightX = rightX,
                    centerY = cardBottom - (if (isStory) 44f else 36f),
                    fillFraction = 0.72f,
                    barScale = if (isStory) 1.38f else 1.15f,
                )
            }
        }

        if (frameOverlay != PosterParticleEffect.NONE) {
            drawPosterParticleEffects(
                canvas = canvas,
                w = w.toFloat(),
                h = h.toFloat(),
                cardRimCorners = listOf(scaledCardRect.right to scaledCardRect.top),
                effect = frameOverlay,
                accentArgb = accent,
                intensity = overlayIntensity,
                metaLabel = "${track.artist.uppercase()} · ${track.title.uppercase()}",
            )
        }

        if (showWatermark) {
            val scaledBottom = scaledCardRect.bottom
            val wmCenterY = if (isStory) {
                (h - 78f).coerceAtLeast(scaledBottom + 44f)
            } else {
                ((scaledBottom + h) * 0.5f).coerceIn(scaledBottom + 36f, h - 42f)
            }
            drawOutsideWatermark(context = context, canvas = canvas, w = w, wmCenterY = wmCenterY)
        }
    }
}
