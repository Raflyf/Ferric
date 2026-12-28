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
    NONE("Off"),
    STARDUST("Stars"),
    HEARTS("Hearts"),
    EMBERS("Embers"),
    AURORA_BOKEH("Bokeh"),
    LIGHT_LEAKS("Leaks"),
    PRISM_SHARDS("Prism"),
    FILM_GRAIN("Grain"),
    NEON_BEAMS("Beams"),
    CONFETTI("Confetti"),
    GALLERY_MAT("Gallery"),
    FILM_35MM("35mm Film"),
    VINYL_PRESS("Vinyl"),
    INSTANT_MOUNT("Instant"),
    SWISS_GRID("Swiss Grid"),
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
    val tiltXDeg: Float = 0f,
    val tiltYDeg: Float = 0f,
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
        cardTiltXDeg: Float = 0f,
        cardTiltYDeg: Float = 0f,
        cardRotationDeg: Float = 0f,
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
                cardTiltXDeg = cardTiltXDeg,
                cardTiltYDeg = cardTiltYDeg,
                cardRotationDeg = cardRotationDeg,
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
        cardTiltXDeg: Float = 0f,
        cardTiltYDeg: Float = 0f,
        cardRotationDeg: Float = 0f,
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
                cardTiltXDeg = cardTiltXDeg,
                cardTiltYDeg = cardTiltYDeg,
                cardRotationDeg = cardRotationDeg,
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
        cardTiltXDeg: Float = 0f,
        cardTiltYDeg: Float = 0f,
        cardRotationDeg: Float = 0f,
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
                cardTiltXDeg = cardTiltXDeg,
                cardTiltYDeg = cardTiltYDeg,
                cardRotationDeg = cardRotationDeg,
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
            backdropBmp.recycle()
            backdropBmp = null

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
                val tiltX = item.tiltXDeg.coerceIn(-30f, 30f)
                val tiltY = item.tiltYDeg.coerceIn(-36f, 36f)
                val perspectiveMatrix = build3dPerspectiveMatrix(
                    cx = centerX,
                    cy = centerY,
                    tiltXDeg = tiltX,
                    tiltYDeg = tiltY,
                    rotationDeg = item.rotationDeg,
                    stageWidthPx = w.toFloat(),
                )

                if (isGlassCard) {
                    val pad = 120
                    val localBg = createBitmap(cw + pad * 2, ch + pad * 2, Bitmap.Config.ARGB_8888)
                    val glassBmp = try {
                        val localCanvas = Canvas(localBg)
                        // Exact inverse of (perspectiveMatrix * T(center) * S(scale) * T(-baseW/2-pad, -baseH/2-pad))
                        // sampled from the LIVE accumulating `bitmap` so overlapping Liquid Glass cards genuinely
                        // refract both the background photo AND earlier cards / subject beneath them!
                        val localToCanvas = Matrix().apply {
                            setTranslate(-baseW * 0.5f - pad, -baseH * 0.5f - pad)
                            postScale(item.scale.coerceAtLeast(0.25f), item.scale.coerceAtLeast(0.25f))
                            postTranslate(centerX, centerY)
                            postConcat(perspectiveMatrix)
                        }
                        val invMat = Matrix()
                        val shader = android.graphics.BitmapShader(
                            bitmap,
                            Shader.TileMode.CLAMP,
                            Shader.TileMode.CLAMP,
                        )
                        if (localToCanvas.invert(invMat)) {
                            shader.setLocalMatrix(invMat)
                        }
                        localCanvas.drawRect(
                            0f,
                            0f,
                            localBg.width.toFloat(),
                            localBg.height.toFloat(),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                this.shader = shader
                            },
                        )
                        buildLiquidGlassCardBitmap(
                            backdropBmp = localBg,
                            cardRect = RectF(pad.toFloat(), pad.toFloat(), pad + baseW, pad + baseH),
                            cornerRadius = corner,
                            glassTintArgb = coverShade.glassTint.toArgb(),
                            sharpDiagonals = false,
                            blurRadius = if (isFrostedCard) 14 else 3,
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

                draw3dCardDynamicSpecular(cardCanvas, cardLocalRect, corner, tiltX, tiltY)

                canvas.withSave {
                    concat(perspectiveMatrix)
                    translate(centerX, centerY)
                    scale(item.scale, item.scale)

                    // Directional 3D floating ambient + contact shadows reacting to horizontal/vertical tilt
                    val shDx = -tiltY * 0.92f
                    val shDy = 24f + tiltX * 0.85f
                    val ambientRect = RectF(
                        -baseW * 0.5f + shDx,
                        -baseH * 0.5f + shDy,
                        baseW * 0.5f + shDx,
                        baseH * 0.5f + shDy,
                    )
                    val ambientShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(140, 0, 0, 0)
                        maskFilter = BlurMaskFilter(44f, BlurMaskFilter.Blur.NORMAL)
                    }
                    drawRoundRect(ambientRect, corner, corner, ambientShadowPaint)

                    val contactRect = RectF(
                        -baseW * 0.5f + shDx * 0.35f,
                        -baseH * 0.5f + 8f + tiltX * 0.25f,
                        baseW * 0.5f + shDx * 0.35f,
                        baseH * 0.5f + 8f + tiltX * 0.25f,
                    )
                    val contactShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(96, 0, 0, 0)
                        maskFilter = BlurMaskFilter(14f, BlurMaskFilter.Blur.NORMAL)
                    }
                    drawRoundRect(contactRect, corner, corner, contactShadowPaint)

                    draw3dGlassExtrusionRim(
                        canvas = this,
                        rect = RectF(-baseW * 0.5f, -baseH * 0.5f, baseW * 0.5f, baseH * 0.5f),
                        corner = corner,
                        tiltXDeg = tiltX,
                        tiltYDeg = tiltY,
                        isLiquid = isGlassCard,
                    )

                    drawBitmap(cardSurfaceBmp, -baseW * 0.5f, -baseH * 0.5f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                }

                val cornerPts = floatArrayOf(baseW * 0.48f, -baseH * 0.48f)
                val fullCornerMat = Matrix().apply {
                    setScale(item.scale, item.scale)
                    postTranslate(centerX, centerY)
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
            PosterParticleEffect.STARDUST -> drawCelestialStardustOverlay(canvas, w, h, s, cardRimCorners, accR, accG, accB, strength)
            PosterParticleEffect.HEARTS -> drawGlassHeartsOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.EMBERS -> drawWarmEmbersOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.AURORA_BOKEH -> drawAuroraBokehOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.LIGHT_LEAKS -> drawWarmHalationOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.PRISM_SHARDS -> drawCrystalPrismOverlay(canvas, w, h, s, cardRimCorners, accR, accG, accB, strength)
            PosterParticleEffect.FILM_GRAIN -> drawAnalogGrainOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.NEON_BEAMS -> drawVolumetricBeamsOverlay(canvas, w, h, s, cardRimCorners, accR, accG, accB, strength)
            PosterParticleEffect.CONFETTI -> drawMetallicConfettiOverlay(canvas, w, h, s, accR, accG, accB, strength)
            PosterParticleEffect.GALLERY_MAT -> drawGalleryMatOverlay(canvas, w, h, s, accR, accG, accB, strength, metaLabel)
            PosterParticleEffect.FILM_35MM -> draw35mmFilmOverlay(canvas, w, h, s, strength, metaLabel)
            PosterParticleEffect.VINYL_PRESS -> drawVinylSleeveOverlay(canvas, w, h, s, strength, metaLabel)
            PosterParticleEffect.INSTANT_MOUNT -> drawInstantMountOverlay(canvas, w, h, s, strength, metaLabel)
            PosterParticleEffect.SWISS_GRID -> drawSwissGridOverlay(canvas, w, h, s, accR, accG, accB, strength, metaLabel)
        }
    }

    /** Refined celestial diffraction stardust: optical 4-point starbursts, subtle constellation hairs & depth dust. */
    private fun drawCelestialStardustOverlay(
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
        fun drawOpticalStar(cx: Float, cy: Float, r: Float, alpha: Float, tinted: Boolean) {
            val a = (alpha * strength).coerceIn(0f, 1f)
            if (a <= 0.02f) return
            val tr = if (tinted) (accR + 255) / 2 else 255
            val tg = if (tinted) (accG + 245) / 2 else 250
            val tb = if (tinted) (accB + 255) / 2 else 255
            // Soft outer chromatic bloom
            val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx,
                    cy,
                    (r * 1.9f).coerceAtLeast(3f),
                    intArrayOf(
                        Color.argb((a * 165f).roundToInt(), 255, 255, 255),
                        Color.argb((a * 78f).roundToInt(), tr, tg, tb),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.36f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, r * 1.9f, halo)

            // Crisp razor 4-point diffraction rays + delicate 45-deg cross glints
            val inner = r * 0.14f
            val mainPath = Path().apply {
                moveTo(cx, cy - r * 1.15f)
                quadTo(cx + inner * 0.6f, cy - inner * 0.6f, cx + r * 1.15f, cy)
                quadTo(cx + inner * 0.6f, cy + inner * 0.6f, cx, cy + r * 1.15f)
                quadTo(cx - inner * 0.6f, cy + inner * 0.6f, cx - r * 1.15f, cy)
                quadTo(cx - inner * 0.6f, cy - inner * 0.6f, cx, cy - r * 1.15f)
                close()
            }
            canvas.drawPath(
                mainPath,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((a * 242f).roundToInt().coerceIn(0, 255), 255, 255, 255)
                },
            )
            val diag = r * 0.56f
            val diagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (1.6f * s).coerceAtLeast(0.8f)
                strokeCap = Paint.Cap.ROUND
                color = Color.argb((a * 140f).roundToInt().coerceIn(0, 220), tr, tg, tb)
            }
            canvas.drawLine(cx - diag, cy - diag, cx + diag, cy + diag, diagPaint)
            canvas.drawLine(cx + diag, cy - diag, cx - diag, cy + diag, diagPaint)
        }

        val starSpecs = listOf(
            floatArrayOf(0.10f, 0.13f, 26f, 0.94f),
            floatArrayOf(0.88f, 0.11f, 30f, 0.96f),
            floatArrayOf(0.16f, 0.36f, 16f, 0.78f),
            floatArrayOf(0.86f, 0.44f, 19f, 0.84f),
            floatArrayOf(0.08f, 0.74f, 25f, 0.90f),
            floatArrayOf(0.91f, 0.70f, 22f, 0.86f),
            floatArrayOf(0.51f, 0.07f, 18f, 0.80f),
            floatArrayOf(0.29f, 0.87f, 20f, 0.82f),
            floatArrayOf(0.75f, 0.85f, 17f, 0.78f),
            floatArrayOf(0.24f, 0.08f, 12f, 0.72f),
            floatArrayOf(0.79f, 0.26f, 13f, 0.72f),
            floatArrayOf(0.14f, 0.58f, 13f, 0.70f),
        )
        // Subtle corner constellation filaments linking top-left and bottom-right stars
        val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.1f * s).coerceAtLeast(0.6f)
            color = Color.argb((54f * strength).roundToInt().coerceIn(0, 110), 255, 255, 255)
        }
        canvas.drawLine(starSpecs[0][0] * w, starSpecs[0][1] * h, starSpecs[9][0] * w, starSpecs[9][1] * h, linkPaint)
        canvas.drawLine(starSpecs[0][0] * w, starSpecs[0][1] * h, starSpecs[2][0] * w, starSpecs[2][1] * h, linkPaint)
        canvas.drawLine(starSpecs[1][0] * w, starSpecs[1][1] * h, starSpecs[10][0] * w, starSpecs[10][1] * h, linkPaint)
        canvas.drawLine(starSpecs[5][0] * w, starSpecs[5][1] * h, starSpecs[8][0] * w, starSpecs[8][1] * h, linkPaint)

        starSpecs.forEachIndexed { idx, spec ->
            drawOpticalStar(spec[0] * w, spec[1] * h, spec[2] * s, spec[3], tinted = idx % 3 == 0)
        }
        cardRimCorners.take(3).forEachIndexed { idx, (sx, sy) ->
            drawOpticalStar(sx, sy, (if (idx == 0) 28f else 20f) * s, 0.92f, tinted = idx % 2 == 1)
        }

        // Luminous micro dust orbs scattered organically around the margins
        var seed = 0x1A2B3C4D
        val dustPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until 26) {
            seed = seed * 1664525 + 1013904223
            val nx = ((seed ushr 16) and 0x7FFF) / 32767f
            seed = seed * 1664525 + 1013904223
            val ny = ((seed ushr 16) and 0x7FFF) / 32767f
            val rDot = (3.5f + (i % 4) * 1.9f) * s
            val cx = nx * w
            val cy = ny * h
            val a = ((125 + (i % 4) * 28) * strength).roundToInt().coerceIn(0, 235)
            dustPaint.shader = RadialGradient(
                cx,
                cy,
                (rDot * 2.5f).coerceAtLeast(2f),
                intArrayOf(Color.argb(a, 255, 252, 248), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(cx, cy, rDot * 2.5f, dustPaint)
        }
    }

    /** Layered 3D frosted iridescent glass hearts with soft depth bokeh and crisp specular rim. */
    private fun drawGlassHeartsOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        fun drawGlassHeart(cx: Float, cy: Float, radius: Float, angleDeg: Float, alpha: Float, tinted: Boolean, softDepth: Boolean) {
            val a = (alpha * strength).coerceIn(0f, 1f)
            if (a <= 0.02f) return
            val baseR = if (tinted) ((accR + 510) / 3).coerceIn(205, 255) else 255
            val baseG = if (tinted) ((accG + 335) / 3).coerceIn(135, 235) else 192
            val baseB = if (tinted) ((accB + 405) / 3).coerceIn(165, 255) else 222

            val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx,
                    cy,
                    (radius * if (softDepth) 2.1f else 1.65f).coerceAtLeast(4f),
                    intArrayOf(
                        Color.argb((a * if (softDepth) 92f else 132f).roundToInt(), baseR, baseG, baseB),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, radius * if (softDepth) 2.1f else 1.65f, halo)

            canvas.withSave {
                translate(cx, cy)
                rotate(angleDeg)
                val r = radius * 0.86f
                val path = Path().apply {
                    moveTo(0f, r * 0.86f)
                    cubicTo(-r * 1.24f, r * 0.16f, -r * 1.14f, -r * 0.88f, -r * 0.36f, -r * 0.88f)
                    cubicTo(-r * 0.08f, -r * 0.88f, 0f, -r * 0.56f, 0f, -r * 0.42f)
                    cubicTo(0f, -r * 0.56f, r * 0.08f, -r * 0.88f, r * 0.36f, -r * 0.88f)
                    cubicTo(r * 1.14f, -r * 0.88f, r * 1.24f, r * 0.16f, 0f, r * 0.86f)
                    close()
                }
                val fillAlpha = if (softDepth) 0.42f else 0.72f
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        -r,
                        -r,
                        r,
                        r,
                        intArrayOf(
                            Color.argb((a * fillAlpha * 210f).roundToInt().coerceIn(0, 210), 255, 255, 255),
                            Color.argb((a * fillAlpha * 160f).roundToInt().coerceIn(0, 185), baseR, baseG, baseB),
                            Color.argb((a * fillAlpha * 95f).roundToInt().coerceIn(0, 130), baseR, (baseG * 0.72f).roundToInt(), baseB),
                        ),
                        floatArrayOf(0f, 0.44f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                drawPath(path, fillPaint)
                if (!softDepth) {
                    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = (radius * 0.095f).coerceIn(1.2f, 3.8f)
                        strokeJoin = Paint.Join.ROUND
                        color = Color.argb((a * 238f).roundToInt().coerceIn(0, 248), 255, minOf(255, baseG + 38), minOf(255, baseB + 22))
                    }
                    drawPath(path, strokePaint)
                    // Crisp glass highlight bead on upper-left lobe
                    drawCircle(
                        -r * 0.42f,
                        -r * 0.36f,
                        r * 0.16f,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb((a * 215f).roundToInt().coerceIn(0, 235), 255, 255, 255)
                        },
                    )
                }
            }
        }

        // Background out-of-focus soft hearts for depth
        val bgHearts = listOf(
            floatArrayOf(0.15f, 0.21f, 52f, -18f, 0.56f),
            floatArrayOf(0.84f, 0.25f, 48f, 14f, 0.52f),
            floatArrayOf(0.16f, 0.78f, 56f, 12f, 0.56f),
            floatArrayOf(0.82f, 0.79f, 50f, -15f, 0.54f),
        )
        bgHearts.forEachIndexed { i, sp ->
            drawGlassHeart(sp[0] * w, sp[1] * h, sp[2] * s, sp[3], sp[4], tinted = i % 2 == 0, softDepth = true)
        }
        // Crisp foreground iridescent glass hearts
        val fgHearts = listOf(
            floatArrayOf(0.10f, 0.13f, 34f, -14f, 0.90f),
            floatArrayOf(0.88f, 0.14f, 30f, 16f, 0.86f),
            floatArrayOf(0.08f, 0.39f, 22f, -20f, 0.76f),
            floatArrayOf(0.91f, 0.44f, 25f, 12f, 0.80f),
            floatArrayOf(0.13f, 0.69f, 31f, -10f, 0.86f),
            floatArrayOf(0.87f, 0.73f, 35f, 18f, 0.90f),
            floatArrayOf(0.50f, 0.07f, 23f, 4f, 0.74f),
            floatArrayOf(0.28f, 0.87f, 27f, -16f, 0.82f),
            floatArrayOf(0.73f, 0.86f, 24f, 14f, 0.78f),
            floatArrayOf(0.49f, 0.89f, 19f, 6f, 0.72f),
        )
        fgHearts.forEachIndexed { idx, sp ->
            drawGlassHeart(sp[0] * w, sp[1] * h, sp[2] * s, sp[3], sp[4], tinted = idx % 2 == 1, softDepth = false)
        }
    }

    /** Cinematic rising golden-amber embers with directional spark trails and warm bokeh glow. */
    private fun drawWarmEmbersOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        val hearthGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                h * 0.54f,
                0f,
                h,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb((48f * strength).roundToInt(), 255, 118, 36),
                    Color.argb((98f * strength).roundToInt(), 255, 74, 18),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, h * 0.54f, w, h, hearthGlow)

        // Large soft foreground bokeh ember orbs
        val bokehEmbers = listOf(
            floatArrayOf(0.12f, 0.86f, 54f, 0.42f),
            floatArrayOf(0.86f, 0.82f, 62f, 0.38f),
            floatArrayOf(0.26f, 0.68f, 36f, 0.32f),
            floatArrayOf(0.76f, 0.62f, 40f, 0.30f),
        )
        bokehEmbers.forEach { sp ->
            val cx = sp[0] * w
            val cy = sp[1] * h
            val r = sp[2] * s
            val a = (sp[3] * strength * 255f).roundToInt().coerceIn(0, 145)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx,
                    cy,
                    r.coerceAtLeast(3f),
                    intArrayOf(
                        Color.argb(a, 255, 186, 78),
                        Color.argb((a * 0.55f).roundToInt(), 255, 96, 26),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, r, p)
        }

        // Drifting glowing embers with rising motion streaks
        val sparks = listOf(
            floatArrayOf(0.08f, 0.88f, 16f, 22f, 0.94f),
            floatArrayOf(0.18f, 0.76f, 12f, 18f, 0.86f),
            floatArrayOf(0.11f, 0.56f, 10f, 14f, 0.78f),
            floatArrayOf(0.22f, 0.34f, 8f, 12f, 0.66f),
            floatArrayOf(0.32f, 0.84f, 13f, 20f, 0.88f),
            floatArrayOf(0.45f, 0.91f, 14f, 16f, 0.84f),
            floatArrayOf(0.59f, 0.82f, 11f, 18f, 0.82f),
            floatArrayOf(0.72f, 0.88f, 15f, 24f, 0.92f),
            floatArrayOf(0.84f, 0.74f, 13f, 20f, 0.88f),
            floatArrayOf(0.91f, 0.58f, 11f, 16f, 0.80f),
            floatArrayOf(0.87f, 0.36f, 9f, 14f, 0.72f),
            floatArrayOf(0.78f, 0.18f, 8f, 12f, 0.62f),
            floatArrayOf(0.15f, 0.19f, 9f, 14f, 0.68f),
            floatArrayOf(0.64f, 0.12f, 7f, 10f, 0.58f),
        )
        sparks.forEachIndexed { idx, sp ->
            val cx = sp[0] * w
            val cy = sp[1] * h
            val r = sp[2] * s
            val driftDeg = if (idx % 2 == 0) -24f else -14f
            val a = (sp[4] * strength).coerceIn(0f, 1f)
            val tailLen = sp[3] * 1.9f * s
            val sparkR = if (idx % 4 == 0) (accR + 255) / 2 else 255
            val sparkG = if (idx % 4 == 0) (accG + 170) / 2 else 168
            val sparkB = if (idx % 4 == 0) (accB + 60) / 2 else 54

            // Directional glowing ember trail
            canvas.withSave {
                translate(cx, cy)
                rotate(driftDeg)
                val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f,
                        0f,
                        0f,
                        tailLen,
                        intArrayOf(
                            Color.argb((a * 210f).roundToInt(), 255, 215, 118),
                            Color.argb((a * 115f).roundToInt(), sparkR, sparkG, sparkB),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 0.45f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                drawOval(RectF(-r * 0.45f, -r * 0.4f, r * 0.45f, tailLen), trail)
            }
            // Outer fire bloom + crisp white-hot core
            val bloom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx,
                    cy,
                    (r * 1.9f).coerceAtLeast(3f),
                    intArrayOf(
                        Color.argb((a * 250f).roundToInt(), 255, 248, 224),
                        Color.argb((a * 185f).roundToInt(), 255, 148, 38),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.38f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, r * 1.9f, bloom)
        }
    }

    /** Multi-layered dreamy cinema aurora bokeh: soft light pools, iridescent aperture rings & catchlights. */
    private fun drawAuroraBokehOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        // Subtle northern-light atmospheric ribbon wash along top & bottom edges
        val topWash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                w,
                h * 0.42f,
                intArrayOf(
                    Color.argb((62f * strength).roundToInt(), 76, 238, 198),
                    Color.argb((54f * strength).roundToInt(), (accR + 120) / 2, (accG + 140) / 2, 255),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h * 0.48f, topWash)

        val bokehSpecs = listOf(
            floatArrayOf(0.11f, 0.14f, 88f, 0.34f, 0f),
            floatArrayOf(0.86f, 0.18f, 108f, 0.30f, 1f),
            floatArrayOf(0.08f, 0.50f, 72f, 0.28f, 2f),
            floatArrayOf(0.92f, 0.56f, 82f, 0.32f, 0f),
            floatArrayOf(0.18f, 0.84f, 114f, 0.34f, 1f),
            floatArrayOf(0.82f, 0.86f, 96f, 0.32f, 2f),
            floatArrayOf(0.46f, 0.09f, 64f, 0.28f, 2f),
            floatArrayOf(0.62f, 0.90f, 76f, 0.30f, 0f),
            floatArrayOf(0.24f, 0.28f, 44f, 0.38f, 1f),
            floatArrayOf(0.76f, 0.34f, 48f, 0.36f, 0f),
            floatArrayOf(0.28f, 0.72f, 42f, 0.34f, 2f),
            floatArrayOf(0.72f, 0.70f, 52f, 0.34f, 1f),
        )
        bokehSpecs.forEach { sp ->
            val cx = sp[0] * w
            val cy = sp[1] * h
            val r = sp[2] * s
            val a = (sp[3] * strength).coerceIn(0f, 1f)
            val tintIdx = sp[4].toInt()
            val cr = when (tintIdx) {
                0 -> (accR + 255) / 2
                1 -> 124
                else -> 255
            }
            val cg = when (tintIdx) {
                0 -> (accG + 255) / 2
                1 -> 238
                else -> 196
            }
            val cb = when (tintIdx) {
                0 -> (accB + 255) / 2
                1 -> 226
                else -> 255
            }
            // Optical aperture bokeh disc with luminous outer ring (classic Petzval/Zeiss bokeh)
            val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx,
                    cy,
                    r.coerceAtLeast(3f),
                    intArrayOf(
                        Color.argb((a * 115f).roundToInt(), cr, cg, cb),
                        Color.argb((a * 165f).roundToInt(), cr, cg, cb),
                        Color.argb((a * 225f).roundToInt(), 255, 255, 255),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.76f, 0.91f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, r, disc)
            // Specular highlight dot
            canvas.drawCircle(
                cx - r * 0.28f,
                cy - r * 0.28f,
                r * 0.14f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((a * 210f).roundToInt().coerceIn(0, 170), 255, 255, 255)
                },
            )
        }
    }

    /**
     * Authentic in-camera handheld glass prism refraction: borderless soft spectral chromatic light
     * dispersion blooms & feathered optical rainbow veils (SCREEN blend, zero hard polygon stickers).
     */
    private fun drawCrystalPrismOverlay(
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
        val screenMode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)

        fun drawFeatheredBloom(
            cx: Float,
            cy: Float,
            rx: Float,
            ry: Float,
            angleDeg: Float,
            r: Int,
            g: Int,
            b: Int,
            peakAlpha: Float,
        ) {
            val a = (peakAlpha * strength).coerceIn(0f, 1f)
            if (a < 0.01f) return
            canvas.withSave {
                translate(cx, cy)
                rotate(angleDeg)
                scale(1f, (ry / rx.coerceAtLeast(1f)).coerceAtLeast(0.08f))
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = screenMode
                    shader = RadialGradient(
                        0f,
                        0f,
                        rx.coerceAtLeast(8f),
                        intArrayOf(
                            Color.argb((a * 255f).roundToInt().coerceIn(0, 255), r, g, b),
                            Color.argb((a * 165f).roundToInt().coerceIn(0, 255), r, g, b),
                            Color.argb((a * 58f).roundToInt().coerceIn(0, 255), r, g, b),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 0.34f, 0.68f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                drawCircle(0f, 0f, rx, p)
            }
        }

        // 1. Top-left handheld prism dispersion cluster: smoothly offset R -> Amber -> Aqua -> Violet optical veils
        drawFeatheredBloom(w * 0.06f, h * 0.14f, w * 0.56f, h * 0.24f, 26f, 255, 118, 178, 0.36f)
        drawFeatheredBloom(w * 0.14f, h * 0.10f, w * 0.52f, h * 0.20f, 26f, 255, 206, 128, 0.32f)
        drawFeatheredBloom(w * 0.22f, h * 0.07f, w * 0.48f, h * 0.18f, 26f, 108, 232, 255, 0.34f)
        drawFeatheredBloom(w * 0.02f, h * 0.24f, w * 0.38f, h * 0.17f, 34f, 168, 134, 255, 0.28f)
        // Bright soft optical hot-core at upper prism refraction entry
        drawFeatheredBloom(w * 0.11f, h * 0.09f, w * 0.22f, h * 0.10f, 26f, 255, 252, 246, 0.30f)

        // 2. Opposing bottom-right prism counter-refraction veil (dreamy cyan-peach-violet separation)
        drawFeatheredBloom(w * 0.94f, h * 0.86f, w * 0.58f, h * 0.24f, -152f, 96, 224, 255, 0.36f)
        drawFeatheredBloom(w * 0.85f, h * 0.90f, w * 0.52f, h * 0.20f, -152f, 255, 186, 124, 0.30f)
        drawFeatheredBloom(w * 0.78f, h * 0.93f, w * 0.48f, h * 0.18f, -152f, 246, 126, 214, 0.30f)
        drawFeatheredBloom(w * 0.96f, h * 0.74f, w * 0.36f, h * 0.16f, -142f, (accR + 220) / 2, (accG + 225) / 2, 255, 0.24f)
        drawFeatheredBloom(w * 0.89f, h * 0.91f, w * 0.20f, h * 0.09f, -152f, 255, 250, 248, 0.26f)

        // 3. Soft out-of-focus chromatic bokeh refraction ghosts (borderless RGB split spheres)
        val ghostSpecs = listOf(
            floatArrayOf(0.84f, 0.20f, 92f * s, 0.20f),
            floatArrayOf(0.16f, 0.78f, 84f * s, 0.18f),
            floatArrayOf(0.90f, 0.48f, 64f * s, 0.14f),
        )
        ghostSpecs.forEach { sp ->
            val gx = sp[0] * w
            val gy = sp[1] * h
            val r = sp[2]
            val a = sp[3]
            val off = r * 0.16f
            drawFeatheredBloom(gx - off, gy - off * 0.5f, r, r, 0f, 255, 132, 188, a)
            drawFeatheredBloom(gx, gy, r * 0.95f, r * 0.95f, 0f, 255, 236, 182, a * 0.75f)
            drawFeatheredBloom(gx + off, gy + off * 0.5f, r, r, 0f, 112, 228, 255, a)
        }

        // 4. Whisper-soft spectral glint kissing the card highlight corner
        cardRimCorners.take(2).forEach { (sx, sy) ->
            drawFeatheredBloom(sx - 6f * s, sy, 62f * s, 26f * s, -22f, 255, 198, 236, 0.24f)
            drawFeatheredBloom(sx + 6f * s, sy, 62f * s, 26f * s, -22f, 128, 234, 255, 0.24f)
            drawFeatheredBloom(sx, sy, 32f * s, 32f * s, 0f, 255, 255, 255, 0.28f)
        }
    }

    /** Clean tactile analog film grain + subtle warm highlight haze & optical vignette (borderless). */
    private fun drawAnalogGrainOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        val vig = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f,
                h * 0.5f,
                maxOf(w, h) * 0.70f,
                intArrayOf(
                    Color.argb((24f * strength).roundToInt(), (accR + 245) / 2, (accG + 235) / 2, 224),
                    Color.TRANSPARENT,
                    Color.argb((112f * strength).roundToInt(), 8, 6, 10),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, vig)
        // Richer two-pass emulsion grain (fine silver + subtle dust fibers)
        drawOrganicGrainLayer(canvas, w, h, s, (strength * 1.25f).coerceAtMost(1f))
        val dustPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.3f * s).coerceAtLeast(0.7f)
            strokeCap = Paint.Cap.ROUND
            color = Color.argb((74f * strength).roundToInt().coerceIn(0, 110), 255, 248, 236)
        }
        canvas.drawLine(w * 0.14f, h * 0.18f, w * 0.155f, h * 0.21f, dustPaint)
        canvas.drawLine(w * 0.84f, h * 0.68f, w * 0.825f, h * 0.705f, dustPaint)
    }

    /**
     * Cinematic atmospheric god-rays & anamorphic lens bloom: 360-degree Gaussian-feathered radial
     * light shafts blended in SCREEN mode (zero sharp triangle cones, zero hard geometric edges).
     */
    private fun drawVolumetricBeamsOverlay(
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
        // 1. Subtle deep-cinema edge framing so atmospheric shafts breathe with depth
        val vig = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f,
                h * 0.48f,
                maxOf(w, h) * 0.78f,
                intArrayOf(Color.TRANSPARENT, Color.argb((58f * strength).roundToInt(), 4, 6, 14)),
                floatArrayOf(0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, vig)

        val screenMode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)

        fun drawAtmosphericShaft(
            cx: Float,
            cy: Float,
            lengthRad: Float,
            beamHalfWidth: Float,
            angleDeg: Float,
            r: Int,
            g: Int,
            b: Int,
            intensity: Float,
        ) {
            val a = (intensity * strength).coerceIn(0f, 1f)
            if (a < 0.01f) return
            val layers = arrayOf(
                floatArrayOf(1.08f, 2.35f, 0.24f), // wide soft atmospheric scatter
                floatArrayOf(0.95f, 1.15f, 0.34f), // mid volumetric haze body
                floatArrayOf(0.76f, 0.42f, 0.26f), // warm inner core glow
            )
            layers.forEachIndexed { idx, spec ->
                val rx = (lengthRad * spec[0]).coerceAtLeast(16f)
                val ry = (beamHalfWidth * spec[1]).coerceAtLeast(8f)
                val la = (a * spec[2]).coerceIn(0f, 1f)
                val cr = if (idx == 2) ((r + 255) / 2) else r
                val cg = if (idx == 2) ((g + 255) / 2) else g
                val cb = if (idx == 2) ((b + 255) / 2) else b
                canvas.withSave {
                    translate(cx, cy)
                    rotate(angleDeg)
                    scale(1f, (ry / rx).coerceAtLeast(0.05f))
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        xfermode = screenMode
                        shader = RadialGradient(
                            0f,
                            0f,
                            rx,
                            intArrayOf(
                                Color.argb((la * 255f).roundToInt().coerceIn(0, 255), cr, cg, cb),
                                Color.argb((la * 150f).roundToInt().coerceIn(0, 255), cr, cg, cb),
                                Color.argb((la * 48f).roundToInt().coerceIn(0, 255), r, g, b),
                                Color.TRANSPARENT,
                            ),
                            floatArrayOf(0f, 0.36f, 0.72f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    drawCircle(0f, 0f, rx, p)
                }
            }
        }

        // 2. Harmonious diagonal studio/sunbeam washes (zero hard edges anywhere)
        val warmR = ((accR * 0.45f) + 140f).roundToInt().coerceIn(170, 255)
        val warmG = ((accG * 0.45f) + 128f).roundToInt().coerceIn(155, 245)
        val warmB = ((accB * 0.35f) + 125f).roundToInt().coerceIn(145, 255)

        // Primary key sunbeam cascading softly from upper-left
        drawAtmosphericShaft(w * 0.22f, h * 0.16f, maxOf(w, h) * 0.56f, 138f * s, 32f, 255, 232, 198, 0.76f)
        // Secondary narrow parallel sunbeam for natural window-blinds depth
        drawAtmosphericShaft(w * 0.42f, h * 0.08f, maxOf(w, h) * 0.46f, 88f * s, 34f, warmR, warmG, warmB, 0.54f)
        // Counter-balanced cool rim haze from upper-right
        drawAtmosphericShaft(w * 0.88f, h * 0.22f, maxOf(w, h) * 0.44f, 118f * s, 144f, 132, 206, 255, 0.48f)
        // Gentle lower bounce mist
        drawAtmosphericShaft(w * 0.76f, h * 0.88f, maxOf(w, h) * 0.38f, 125f * s, -148f, warmR, warmG, warmB, 0.36f)

        // 3. Soft feathered anamorphic cinema glint near upper-right highlight corner
        val anchor = cardRimCorners.firstOrNull() ?: (w * 0.78f to h * 0.20f)
        val ax = anchor.first.coerceIn(w * 0.16f, w * 0.84f)
        val ay = anchor.second.coerceIn(h * 0.12f, h * 0.82f)
        drawAtmosphericShaft(ax, ay, 190f * s, 14f * s, 0f, 210, 236, 255, 0.58f)
        drawAtmosphericShaft(ax, ay, 66f * s, 54f * s, 0f, 255, 252, 246, 0.42f)

        // 4. Subtle airborne dust motes glowing softly inside the key beam
        val motes = arrayOf(
            floatArrayOf(0.18f, 0.16f, 3.6f, 0.55f),
            floatArrayOf(0.28f, 0.22f, 2.8f, 0.45f),
            floatArrayOf(0.36f, 0.14f, 4.2f, 0.42f),
            floatArrayOf(0.24f, 0.31f, 2.4f, 0.38f),
            floatArrayOf(0.74f, 0.24f, 3.0f, 0.40f),
            floatArrayOf(0.82f, 0.32f, 2.6f, 0.36f),
            floatArrayOf(0.68f, 0.82f, 3.4f, 0.34f),
        )
        motes.forEach { m ->
            val mx = m[0] * w
            val my = m[1] * h
            val mr = (m[2] * s * 2.4f).coerceAtLeast(3f)
            val ma = (m[3] * strength * 210f).roundToInt().coerceIn(0, 220)
            val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = screenMode
                shader = RadialGradient(
                    mx,
                    my,
                    mr,
                    intArrayOf(Color.argb(ma, 255, 248, 236), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(mx, my, mr, mp)
        }
    }

    /** Editorial metallic-foil & pearl confetti: twisting curved ribbons, metallic diamonds & bokeh dots. */
    private fun drawMetallicConfettiOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
        strength: Float,
    ) {
        val paletteCols = intArrayOf(
            Color.rgb(255, 218, 132), // champagne gold
            Color.rgb(242, 246, 255), // silver pearl
            Color.rgb(255, 148, 198), // rose foil
            Color.rgb(122, 226, 255), // ice cyan
            Color.rgb((accR + 255) / 2, (accG + 225) / 2, (accB + 255) / 2), // album accent foil
        )
        val pieces = listOf(
            floatArrayOf(0.09f, 0.11f, 30f, -28f, 0f, 0.92f),
            floatArrayOf(0.22f, 0.07f, 22f, 42f, 1f, 0.84f),
            floatArrayOf(0.42f, 0.09f, 26f, -15f, 4f, 0.86f),
            floatArrayOf(0.76f, 0.08f, 28f, 34f, 2f, 0.90f),
            floatArrayOf(0.91f, 0.14f, 32f, -40f, 0f, 0.92f),
            floatArrayOf(0.07f, 0.32f, 24f, 25f, 3f, 0.80f),
            floatArrayOf(0.92f, 0.36f, 26f, -22f, 1f, 0.82f),
            floatArrayOf(0.11f, 0.58f, 28f, -35f, 2f, 0.86f),
            floatArrayOf(0.89f, 0.62f, 24f, 48f, 4f, 0.84f),
            floatArrayOf(0.09f, 0.82f, 32f, 18f, 0f, 0.90f),
            floatArrayOf(0.26f, 0.89f, 24f, -45f, 3f, 0.82f),
            floatArrayOf(0.54f, 0.91f, 26f, 28f, 1f, 0.84f),
            floatArrayOf(0.79f, 0.87f, 30f, -18f, 2f, 0.88f),
            floatArrayOf(0.92f, 0.81f, 25f, 38f, 4f, 0.86f),
            floatArrayOf(0.18f, 0.22f, 18f, -52f, 1f, 0.72f),
            floatArrayOf(0.81f, 0.26f, 20f, 20f, 0f, 0.76f),
            floatArrayOf(0.20f, 0.73f, 19f, 55f, 4f, 0.76f),
            floatArrayOf(0.82f, 0.74f, 21f, -30f, 3f, 0.78f),
        )
        pieces.forEachIndexed { idx, sp ->
            val cx = sp[0] * w
            val cy = sp[1] * h
            val len = sp[2] * s
            val rot = sp[3]
            val col = paletteCols[sp[4].toInt() % paletteCols.size]
            val r = Color.red(col)
            val g = Color.green(col)
            val b = Color.blue(col)
            val a = (sp[5] * strength).coerceIn(0f, 1f)

            canvas.withSave {
                translate(cx, cy)
                rotate(rot)
                if (idx % 3 == 0) {
                    // Twisting curved metallic foil ribbon
                    val ribbon = Path().apply {
                        moveTo(-len * 0.65f, -len * 0.22f)
                        quadTo(0f, -len * 0.55f, len * 0.65f, len * 0.08f)
                        lineTo(len * 0.52f, len * 0.36f)
                        quadTo(0f, -len * 0.14f, -len * 0.58f, len * 0.12f)
                        close()
                    }
                    val foilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            -len * 0.65f,
                            0f,
                            len * 0.65f,
                            0f,
                            intArrayOf(
                                Color.argb((a * 215f).roundToInt(), r, g, b),
                                Color.argb((a * 248f).roundToInt(), 255, 255, 255),
                                Color.argb((a * 195f).roundToInt(), (r * 0.85f).roundToInt(), (g * 0.85f).roundToInt(), (b * 0.85f).roundToInt()),
                            ),
                            floatArrayOf(0f, 0.48f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    drawPath(ribbon, foilPaint)
                } else if (idx % 3 == 1) {
                    // Metallic diamond foil confetti
                    val d = len * 0.45f
                    val diamond = Path().apply {
                        moveTo(0f, -d)
                        lineTo(d * 0.68f, 0f)
                        lineTo(0f, d)
                        lineTo(-d * 0.68f, 0f)
                        close()
                    }
                    drawPath(
                        diamond,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = LinearGradient(
                                -d,
                                -d,
                                d,
                                d,
                                intArrayOf(
                                    Color.argb((a * 245f).roundToInt(), 255, 255, 255),
                                    Color.argb((a * 215f).roundToInt(), r, g, b),
                                ),
                                floatArrayOf(0f, 1f),
                                Shader.TileMode.CLAMP,
                            )
                        },
                    )
                } else {
                    // Glowing pearl micro-dot confetti
                    val dotR = len * 0.24f
                    drawCircle(
                        0f,
                        0f,
                        dotR * 1.8f,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = RadialGradient(
                                0f,
                                0f,
                                (dotR * 1.8f).coerceAtLeast(2f),
                                intArrayOf(Color.argb((a * 235f).roundToInt(), 255, 255, 255), Color.argb((a * 165f).roundToInt(), r, g, b), Color.TRANSPARENT),
                                floatArrayOf(0f, 0.50f, 1f),
                                Shader.TileMode.CLAMP,
                            )
                        },
                    )
                }
            }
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

    /** Shared dimensionless camera-distance ratio so Compose preview and PNG/MP4 exports produce identical 3D perspective. */
    internal const val SHARE_3D_CAMERA_RATIO = 0.058f

    internal fun build3dPerspectiveMatrix(
        cx: Float,
        cy: Float,
        tiltXDeg: Float,
        tiltYDeg: Float,
        rotationDeg: Float = 0f,
        stageWidthPx: Float = 1080f,
    ): Matrix {
        val m = Matrix()
        val has3d = abs(tiltXDeg) > 0.05f || abs(tiltYDeg) > 0.05f || abs(rotationDeg) > 0.05f
        if (!has3d) return m
        val camDist = (stageWidthPx * SHARE_3D_CAMERA_RATIO).coerceAtLeast(16f)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            // Use the exact same Android RenderNode projection engine that Compose GraphicsLayerV29 uses,
            // guaranteeing 1:1 matching rotation signs, Euler order, and perspective foreshortening.
            val node = android.graphics.RenderNode("ferricShare3d")
            val dim = stageWidthPx.roundToInt().coerceAtLeast(1)
            node.setPosition(0, 0, dim, dim)
            node.pivotX = cx
            node.pivotY = cy
            node.rotationX = tiltXDeg.coerceIn(-35f, 35f)
            node.rotationY = tiltYDeg.coerceIn(-40f, 40f)
            node.rotationZ = rotationDeg
            node.cameraDistance = camDist
            node.getMatrix(m)
            return m
        }
        val camera = Camera()
        camera.save()
        camera.setLocation(0f, 0f, -camDist)
        camera.rotateX(tiltXDeg.coerceIn(-35f, 35f))
        camera.rotateY(tiltYDeg.coerceIn(-40f, 40f))
        camera.rotateZ(-rotationDeg)
        camera.getMatrix(m)
        camera.restore()
        m.preTranslate(-cx, -cy)
        m.postTranslate(cx, cy)
        return m
    }

    /** Crisp sculptural 3D edge bevel thickness rendered proportionally to tilt angle (invisible when flat). */
    internal fun draw3dGlassExtrusionRim(
        canvas: Canvas,
        rect: RectF,
        corner: Float,
        tiltXDeg: Float,
        tiltYDeg: Float,
        isLiquid: Boolean,
    ) {
        val mag = hypot(tiltXDeg, tiltYDeg)
        if (mag < 1.5f) return
        val maxDepth = ((mag / 26f).coerceIn(0f, 1f) * 11f).coerceAtLeast(2.5f)
        val dx = (-tiltYDeg / 28f).coerceIn(-1f, 1f) * maxDepth
        val dy = (tiltXDeg / 24f).coerceIn(-1f, 1f) * maxDepth
        val steps = 3
        for (i in steps downTo 1) {
            val f = i.toFloat() / steps.toFloat()
            val shifted = RectF(rect).apply { offset(dx * f, dy * f) }
            val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3.2f
                color = if (isLiquid) {
                    Color.argb((68f * (1.15f - f * 0.55f)).roundToInt().coerceIn(22, 95), 228, 240, 255)
                } else {
                    Color.argb((84f * (1.15f - f * 0.55f)).roundToInt().coerceIn(28, 110), 255, 255, 255)
                }
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((42f * f).roundToInt().coerceIn(14, 58), 10, 14, 24)
            }
            canvas.drawRoundRect(shifted, corner, corner, fillPaint)
            canvas.drawRoundRect(shifted, corner, corner, edgePaint)
        }
    }

    /** Dynamic diagonal glass specular light sweep that shifts realistically with 3D horizontal/vertical tilt. */
    internal fun draw3dCardDynamicSpecular(
        canvas: Canvas,
        rect: RectF,
        corner: Float,
        tiltXDeg: Float,
        tiltYDeg: Float,
    ) {
        val mag = hypot(tiltXDeg, tiltYDeg)
        if (mag < 1.2f) return
        val intensity = (mag / 26f).coerceIn(0.18f, 1f)
        val w = rect.width().coerceAtLeast(1f)
        val h = rect.height().coerceAtLeast(1f)
        val shiftFrac = (0.5f + tiltYDeg / 56f - tiltXDeg / 64f).coerceIn(0.12f, 0.88f)
        val clipPath = Path().apply { addRoundRect(rect, corner, corner, Path.Direction.CW) }
        canvas.withSave {
            clipPath(clipPath)
            val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    rect.left,
                    rect.top,
                    rect.right,
                    rect.bottom,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.argb((42f * intensity).roundToInt(), 255, 255, 255),
                        Color.argb((92f * intensity).roundToInt(), 255, 255, 255),
                        Color.argb((34f * intensity).roundToInt(), 215, 236, 255),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(
                        (shiftFrac - 0.34f).coerceIn(0f, 0.90f),
                        (shiftFrac - 0.14f).coerceIn(0.02f, 0.93f),
                        shiftFrac,
                        (shiftFrac + 0.14f).coerceIn(0.06f, 0.98f),
                        (shiftFrac + 0.36f).coerceIn(0.10f, 1f),
                    ),
                    Shader.TileMode.CLAMP,
                )
            }
            drawRect(rect.left, rect.top, rect.left + w, rect.top + h, sweepPaint)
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
        cardTransformMatrix: Matrix? = null,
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
            val glassCardBmp = if (cardTransformMatrix != null) {
                val pad = 96
                val cw = cardRect.width().roundToInt().coerceAtLeast(4)
                val ch = cardRect.height().roundToInt().coerceAtLeast(4)
                val localBg = createBitmap(cw + pad * 2, ch + pad * 2, Bitmap.Config.ARGB_8888)
                try {
                    val localToBackdrop = Matrix().apply {
                        setTranslate(cardRect.left - pad, cardRect.top - pad)
                        postConcat(cardTransformMatrix)
                    }
                    val invMat = Matrix()
                    val shader = android.graphics.BitmapShader(
                        backdropBmp,
                        Shader.TileMode.CLAMP,
                        Shader.TileMode.CLAMP,
                    )
                    if (localToBackdrop.invert(invMat)) {
                        shader.setLocalMatrix(invMat)
                    }
                    Canvas(localBg).drawRect(
                        0f,
                        0f,
                        localBg.width.toFloat(),
                        localBg.height.toFloat(),
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                            this.shader = shader
                        },
                    )
                    buildLiquidGlassCardBitmap(
                        backdropBmp = localBg,
                        cardRect = RectF(pad.toFloat(), pad.toFloat(), pad + cardRect.width(), pad + cardRect.height()),
                        cornerRadius = corner,
                        glassTintArgb = shade.glassTint.toArgb(),
                        sharpDiagonals = sharpDiagonals,
                        blurRadius = if (isFrosted) 14 else 3,
                        frosted = isFrosted,
                    )
                } finally {
                    localBg.recycle()
                }
            } else {
                buildLiquidGlassCardBitmap(
                    backdropBmp = backdropBmp,
                    cardRect = cardRect,
                    cornerRadius = corner,
                    glassTintArgb = shade.glassTint.toArgb(),
                    sharpDiagonals = sharpDiagonals,
                    blurRadius = if (isFrosted) 14 else 3,
                    frosted = isFrosted,
                )
            }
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
        if (isLiquid && style == ShareCardStyle.LIQUID_GLASS) {
            // 1. Subtle recessed dark refractive trough just inside the outer glass bevel (3D thickness)
            val innerRect = RectF(cardRect).apply { inset(3.2f, 3.2f) }
            val innerR = (corner - 3.2f).coerceAtLeast(2f)
            val innerGroove = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = 2.6f
                color = Color.argb(38, 6, 10, 18)
            }
            canvas.drawRoundRect(innerRect, innerR, innerR, innerGroove)

            // 2. Crisp opposing twin-arc Apple iOS 26 specular catchlight rim (top-left bright + bottom-right caustic)
            val outerRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = 4.2f
                shader = LinearGradient(
                    cardRect.left,
                    cardRect.top,
                    cardRect.right,
                    cardRect.bottom,
                    intArrayOf(
                        Color.argb(242, 255, 255, 255),
                        Color.argb(122, 240, 248, 255),
                        Color.argb(34, 255, 255, 255),
                        Color.argb(105, 218, 240, 255),
                        Color.argb(196, 242, 248, 255),
                    ),
                    floatArrayOf(0f, 0.22f, 0.50f, 0.78f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(cardRect, corner, corner, outerRim)

            // 3. Hairline crystalline top-edge optical specular catchlight
            val topInner = RectF(cardRect).apply { inset(1.4f, 1.4f) }
            val topInnerR = (corner - 1.4f).coerceAtLeast(2f)
            val topCatch = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = 1.6f
                shader = LinearGradient(
                    cardRect.left,
                    cardRect.top,
                    cardRect.left,
                    cardRect.bottom,
                    intArrayOf(
                        Color.argb(180, 255, 255, 255),
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                        Color.argb(95, 224, 242, 255),
                    ),
                    floatArrayOf(0f, 0.20f, 0.82f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(topInner, topInnerR, topInnerR, topCatch)
            return
        }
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
            saturation = if (frosted) 1.32f else 1.78f,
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
        // True iOS 26 Liquid Glass optical lens: crystal-clear magnified center + bold Snell meniscus
        // refraction & chromatic dispersion ring along the outer curved bezel.
        val refractionHeight = if (frosted) {
            min(cardW * 0.085f, minHalf * 0.56f).coerceIn(28f, 76f)
        } else {
            min(cardW * 0.145f, minHalf * 0.68f).coerceIn(52f, 122f)
        }
        val refractionAmount = if (frosted) {
            min(cardW * 0.032f, minHalf * 0.24f).coerceIn(12f, 30f)
        } else {
            min(cardW * 0.132f, minHalf * 0.58f).coerceIn(46f, 112f)
        }
        val dispersion = if (frosted) 0.25f else 1.28f
        val circleMaxC = 0.945f
        val circleNorm = 1f - sqrt(1f - circleMaxC * circleMaxC)
        val invHalfW = 1f / halfW
        val invHalfH = 1f / halfH
        val maxSrcX = (srcW - 2).coerceAtLeast(0)
        val maxSrcY = (srcH - 2).coerceAtLeast(0)
        val boxRatio = if (sharpDiagonals) 0f else ((minHalf - r) / max(minHalf * 0.35f, 1f)).coerceIn(0f, 1f)
        val smoothBand = max(minHalf * 0.55f, 36f)
        val domeScaleX = if (frosted) 0.028f else 0.042f
        val domeScaleY = if (frosted) 0.028f else 0.042f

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

        val anchorA = if (frosted) 0.30f else 0.045f
        val anchorR = (0.04f + (Color.red(glassTintArgb) / 255f) * 0.14f) * 255f
        val anchorG = (0.05f + (Color.green(glassTintArgb) / 255f) * 0.14f) * 255f
        val anchorB = (0.08f + (Color.blue(glassTintArgb) / 255f) * 0.14f) * 255f
        val frostA = if (frosted) 0.14f else 0.025f

        for (py in 0 until cardH) {
            val cy = py - halfH
            val ay = abs(cy)
            val aspectY = cy * invHalfH
            val tY = py.toFloat() / cardH.toFloat()
            val sheenA = if (frosted) {
                when {
                    tY < 0.32f -> 0.12f * (1f - tY / 0.32f)
                    tY > 0.76f -> 0.05f * ((tY - 0.76f) / 0.24f)
                    else -> 0f
                }
            } else {
                val lipDist = (aspectY + 0.86f) * 4.4f
                kotlin.math.exp(-(lipDist * lipDist)) * 0.16f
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
                val combinedCurve = if (frosted) {
                    fullSurfaceCurve * 0.70f + rimCurve * 0.30f
                } else {
                    val meniscus = rimCurve.toDouble().pow(1.32).toFloat()
                    fullSurfaceCurve * 0.07f + meniscus * 0.80f
                }

                val gqx = ax - gradBoxW
                val gqy = ay - gradBoxH
                val axisBand = max(minHalf * 0.42f, 8f)
                val sxRaw = (cx / axisBand).coerceIn(-1f, 1f)
                val syRaw = (cy / axisBand).coerceIn(-1f, 1f)
                val sSmoothX = if (sharpDiagonals) {
                    if (cx >= 0f) 1f else -1f
                } else {
                    val axS = abs(sxRaw)
                    (if (cx >= 0f) 1f else -1f) * (axS * axS * (3f - 2f * axS))
                }
                val sSmoothY = if (sharpDiagonals) {
                    if (cy >= 0f) 1f else -1f
                } else {
                    val ayS = abs(syRaw)
                    (if (cy >= 0f) 1f else -1f) * (ayS * ayS * (3f - 2f * ayS))
                }
                val gbx: Float
                val gby: Float
                if (gqx >= 0f || gqy >= 0f) {
                    val mx = max(gqx, 0f) + 1e-4f
                    val my = max(gqy, 0f) + 1e-4f
                    val gl = hypot(mx, my)
                    gbx = sSmoothX * (mx / gl)
                    gby = sSmoothY * (my / gl)
                } else if (sharpDiagonals) {
                    val stepG = if (gqy <= gqx) 1f else 0f
                    gbx = sSmoothX * stepG
                    gby = sSmoothY * (1f - stepG)
                } else {
                    val normDiff = ((gqx - gqy + smoothBand) / (2f * smoothBand)).coerceIn(0f, 1f)
                    val wSmooth = normDiff * normDiff * (3f - 2f * normDiff)
                    val gl = hypot(wSmooth + 1e-4f, (1f - wSmooth) + 1e-4f)
                    gbx = sSmoothX * (wSmooth / gl)
                    gby = sSmoothY * ((1f - wSmooth) / gl)
                }

                val radialLen = hypot(aspectX, aspectY).coerceAtLeast(0.25f)
                val rx = aspectX / radialLen
                val ry = aspectY / radialLen
                val pillWeight = 0.28f * (1f - 0.35f * u)
                val pillX = gbx + rx * pillWeight
                val pillY = gby + ry * pillWeight
                val pillLen = hypot(pillX, pillY).coerceAtLeast(1f)
                val gx: Float
                val gy: Float
                if (boxRatio <= 0.001f) {
                    gx = pillX / pillLen
                    gy = pillY / pillLen
                } else {
                    val boxMix = (0.88f * (1f - edgeT * 0.65f)).coerceIn(0f, 1f)
                    val boxX = gbx + (rx - gbx) * boxMix
                    val boxY = gby + (ry - gby) * boxMix
                    val boxLen = hypot(boxX, boxY).coerceAtLeast(1f)
                    val mx = (pillX / pillLen) + ((boxX / boxLen) - (pillX / pillLen)) * boxRatio
                    val my = (pillY / pillLen) + ((boxY / boxLen) - (pillY / pillLen)) * boxRatio
                    val mLen = hypot(mx, my).coerceAtLeast(1f)
                    gx = mx / mLen
                    gy = my / mLen
                }

                val barrelX = cx * (domeScaleX * (0.45f + 0.55f * u))
                val barrelY = cy * (domeScaleY * (0.35f + 0.65f * u))
                val bend = combinedCurve * refractionAmount
                val refX = (px + offX) - (barrelX + gx * bend)
                val refY = (py + offY) - (barrelY + gy * bend)

                val cornerBias = 0.36f + 0.64f * (abs(aspectX) * abs(aspectY) * 1.35f).coerceIn(0f, 1f)
                val dispStrength = if (frosted) {
                    dispersion * (0.32f * fullSurfaceCurve + 0.68f * rimCurve * cornerBias)
                } else {
                    dispersion * (0.14f * fullSurfaceCurve + 0.86f * rimCurve.toDouble().pow(1.25).toFloat() * (0.55f + 0.45f * cornerBias))
                }
                val dispMag = (dispStrength * (refractionAmount * 0.18f + 3.6f)).coerceAtMost(if (frosted) 6.5f else 13.5f)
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

                if (!frosted) {
                    // Recessed refractive dark groove just behind outer lip -> physical 3D glass thickness
                    val t1 = ((edgeT - 0.52f) / 0.30f).coerceIn(0f, 1f)
                    val s1 = t1 * t1 * (3f - 2f * t1)
                    val t2 = ((edgeT - 0.84f) / 0.15f).coerceIn(0f, 1f)
                    val s2 = t2 * t2 * (3f - 2f * t2)
                    val troughMul = 1f - (s1 * (1f - s2) * 0.14f)
                    red *= troughMul
                    green *= troughMul
                    blue *= troughMul

                    // Twin opposing Fresnel internal-reflection caustic arcs (top-left + bottom-right)
                    val fresnel = rimCurve.toDouble().pow(2.15).toFloat()
                    val ld = -gx * 0.7071f - gy * 0.7071f
                    val topArc = ld.coerceAtLeast(0f).toDouble().pow(1.35).toFloat()
                    val botArc = (-ld).coerceAtLeast(0f).toDouble().pow(1.55).toFloat()
                    val caustic = fresnel * (0.28f * topArc + 0.20f * botArc + 0.06f)
                    val lipAdd = sheenA * (1f - 0.30f * abs(aspectX))
                    val add = (caustic + lipAdd).coerceIn(0f, 0.45f)
                    red += (255f - red) * add
                    green += (255f - green) * add
                    blue += (255f - blue) * add
                } else if (sheenA > 0f) {
                    red += (255f - red) * sheenA
                    green += (255f - green) * sheenA
                    blue += (255f - blue) * sheenA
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
        cardTiltXDeg: Float = 0f,
        cardTiltYDeg: Float = 0f,
        cardRotationDeg: Float = 0f,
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
        val has3dCardTransform = abs(cardTiltXDeg) > 0.05f || abs(cardTiltYDeg) > 0.05f || abs(cardRotationDeg) > 0.05f
        val card3dMatrix = if (has3dCardTransform) {
            build3dPerspectiveMatrix(
                cx = rawCenterX,
                cy = rawCenterY,
                tiltXDeg = cardTiltXDeg,
                tiltYDeg = cardTiltYDeg,
                rotationDeg = cardRotationDeg,
                stageWidthPx = w.toFloat(),
            )
        } else {
            null
        }

        canvas.withSave {
            if (card3dMatrix != null) {
                concat(card3dMatrix)
                draw3dGlassExtrusionRim(
                    canvas = this,
                    rect = scaledCardRect,
                    corner = corner,
                    tiltXDeg = cardTiltXDeg,
                    tiltYDeg = cardTiltYDeg,
                    isLiquid = isLiquid,
                )
            }
            drawShareCardShell(
                canvas = this,
                cardRect = scaledCardRect,
                corner = corner,
                style = style,
                backdropBmp = backdropBmp,
                shade = shade,
                sharpDiagonals = false,
                cardTransformMatrix = card3dMatrix,
            )
            draw3dCardDynamicSpecular(this, scaledCardRect, corner, cardTiltXDeg, cardTiltYDeg)
            backdropBmp?.recycle()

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
