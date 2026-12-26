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
    AMOLED("AMOLED"),
    ADAPTIVE_GRADIENT("Adaptive"),
}

enum class ShareVideoLayout(val label: String) {
    LYRIC_CARD("Lyric Card"),
    PLAYER_LYRICS("Player + Lyrics"),
}

enum class CollageCardVariant(val label: String) {
    WIDGET_PLAYER("Player"),
    LYRIC_CARD("Lyrics"),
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
        customBackgroundUri: Uri? = null,
        backdropTrackCoverUrl: String? = null,
        bgDarken: Float = 0.22f,
        bgBlurFraction: Float = 0f,
        subjectCutoutEnabled: Boolean = false,
        subjectCutoutEffect: SubjectCutoutEffect = SubjectCutoutEffect.NONE,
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
                customBackgroundUri = customBackgroundUri,
                backdropTrackCoverUrl = backdropTrackCoverUrl,
                bgDarken = bgDarken,
                bgBlurFraction = bgBlurFraction,
                subjectCutoutEnabled = subjectCutoutEnabled,
                subjectCutoutEffect = subjectCutoutEffect,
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
        customBackgroundUri: Uri? = null,
        backdropTrackCoverUrl: String? = null,
        bgDarken: Float = 0.22f,
        bgBlurFraction: Float = 0f,
        subjectCutoutEnabled: Boolean = false,
        subjectCutoutEffect: SubjectCutoutEffect = SubjectCutoutEffect.NONE,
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
                customBackgroundUri = customBackgroundUri,
                backdropTrackCoverUrl = backdropTrackCoverUrl,
                bgDarken = bgDarken,
                bgBlurFraction = bgBlurFraction,
                subjectCutoutEnabled = subjectCutoutEnabled,
                subjectCutoutEffect = subjectCutoutEffect,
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
        customBackgroundUri: Uri?,
        backdropTrackCoverUrl: String? = null,
        bgDarken: Float,
        bgBlurFraction: Float,
        subjectCutoutEnabled: Boolean,
        subjectCutoutEffect: SubjectCutoutEffect = SubjectCutoutEffect.NONE,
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
            val isLiquidCard = style == ShareCardStyle.LIQUID_GLASS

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

                if (isLiquidCard) {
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
                            blurRadius = 8,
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
                            Color.argb(248, 13, 14, 18)
                        } else {
                            Color.argb(182, 18, 22, 34)
                        }
                    }
                    cardCanvas.drawRoundRect(cardLocalRect, corner, corner, matteFill)
                }

                drawCardSpecBorder(cardCanvas, cardLocalRect, corner, isLiquid = isLiquidCard, style = style)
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

                val tiltY = (-item.offsetXNorm * 30f).coerceIn(-12f, 12f)
                val tiltX = (item.offsetYNorm * 16f).coerceIn(-8f, 8f)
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

                    // Deep soft ambient drop shadow + 3D extruded glass slab edge
                    val shadowRect = RectF(-baseW * 0.5f, -baseH * 0.5f + 22f, baseW * 0.5f, baseH * 0.5f + 22f)
                    val dropShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(145, 0, 0, 0)
                        maskFilter = BlurMaskFilter(40f, BlurMaskFilter.Blur.NORMAL)
                    }
                    drawRoundRect(shadowRect, corner, corner, dropShadowPaint)

                    val slabDx = -tiltY * 0.85f
                    val slabDy = 7f + tiltX * 0.55f
                    val slabRect = RectF(-baseW * 0.5f + slabDx, -baseH * 0.5f + slabDy, baseW * 0.5f + slabDx, baseH * 0.5f + slabDy)
                    val slabFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(if (isLiquidCard) 96 else 120, 225, 232, 245)
                    }
                    drawRoundRect(slabRect, corner, corner, slabFill)
                    val slabEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        this.style = Paint.Style.STROKE
                        strokeWidth = 3f
                        color = Color.argb(115, 255, 255, 255)
                    }
                    drawRoundRect(slabRect, corner, corner, slabEdge)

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
    ) {
        if (effect == PosterParticleEffect.NONE || w <= 1f || h <= 1f) return
        val s = (w / 1080f).coerceIn(0.18f, 2f)
        val accR = Color.red(accentArgb)
        val accG = Color.green(accentArgb)
        val accB = Color.blue(accentArgb)

        when (effect) {
            PosterParticleEffect.NONE -> Unit
            PosterParticleEffect.STARDUST -> {
                cardRimCorners.forEachIndexed { idx, (sx, sy) ->
                    val r = (if (idx % 2 == 0) 36f else 28f) * s
                    drawSparkleStar(canvas, sx, sy, r, Color.argb(242, 255, 255, 255))
                }
                val starSpecs = listOf(
                    floatArrayOf(0.11f, 0.14f, 19f, 0.88f),
                    floatArrayOf(0.87f, 0.12f, 23f, 0.92f),
                    floatArrayOf(0.18f, 0.42f, 13f, 0.72f),
                    floatArrayOf(0.84f, 0.46f, 16f, 0.80f),
                    floatArrayOf(0.09f, 0.76f, 21f, 0.88f),
                    floatArrayOf(0.90f, 0.72f, 18f, 0.84f),
                    floatArrayOf(0.50f, 0.08f, 15f, 0.74f),
                    floatArrayOf(0.34f, 0.88f, 16f, 0.76f),
                    floatArrayOf(0.71f, 0.86f, 14f, 0.74f),
                    floatArrayOf(0.24f, 0.09f, 10f, 0.70f),
                    floatArrayOf(0.78f, 0.28f, 11f, 0.68f),
                    floatArrayOf(0.15f, 0.61f, 11f, 0.66f),
                )
                starSpecs.forEachIndexed { idx, spec ->
                    val px = spec[0] * w
                    val py = spec[1] * h
                    val r = spec[2] * s
                    val a = (spec[3] * 255f).roundToInt().coerceIn(85, 248)
                    val col = if (idx % 3 == 0) {
                        Color.argb(a, (accR + 255) / 2, (accG + 255) / 2, (accB + 255) / 2)
                    } else {
                        Color.argb(a, 255, 255, 255)
                    }
                    drawSparkleStar(canvas, px, py, r, col)
                }
                val microDots = listOf(
                    0.07f to 0.26f, 0.93f to 0.34f, 0.06f to 0.55f, 0.91f to 0.59f,
                    0.42f to 0.14f, 0.61f to 0.18f, 0.27f to 0.79f, 0.79f to 0.81f,
                    0.37f to 0.06f, 0.66f to 0.93f,
                )
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
                microDots.forEachIndexed { i, (nx, ny) ->
                    val rDot = (3.4f + (i % 3) * 1.4f) * s
                    val cx = nx * w
                    val cy = ny * h
                    dotPaint.shader = RadialGradient(
                        cx,
                        cy,
                        (rDot * 2.4f).coerceAtLeast(2f),
                        intArrayOf(
                            Color.argb(if (i % 2 == 0) 215 else 165, 255, 255, 255),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawCircle(cx, cy, rDot * 2.4f, dotPaint)
                }
            }
            PosterParticleEffect.HEARTS -> {
                val heartSpecs = listOf(
                    floatArrayOf(0.11f, 0.13f, 34f, -14f, 0.86f),
                    floatArrayOf(0.87f, 0.15f, 30f, 16f, 0.82f),
                    floatArrayOf(0.08f, 0.38f, 22f, -20f, 0.72f),
                    floatArrayOf(0.91f, 0.43f, 26f, 12f, 0.76f),
                    floatArrayOf(0.14f, 0.69f, 32f, -10f, 0.84f),
                    floatArrayOf(0.86f, 0.73f, 36f, 18f, 0.88f),
                    floatArrayOf(0.50f, 0.07f, 24f, 4f, 0.70f),
                    floatArrayOf(0.28f, 0.87f, 28f, -16f, 0.78f),
                    floatArrayOf(0.73f, 0.86f, 24f, 14f, 0.74f),
                    floatArrayOf(0.21f, 0.24f, 18f, 8f, 0.62f),
                    floatArrayOf(0.79f, 0.29f, 19f, -12f, 0.64f),
                    floatArrayOf(0.49f, 0.89f, 20f, 6f, 0.68f),
                )
                heartSpecs.forEachIndexed { idx, spec ->
                    drawVectorHeart(
                        canvas = canvas,
                        cx = spec[0] * w,
                        cy = spec[1] * h,
                        radius = spec[2] * s,
                        angleDeg = spec[3],
                        alpha = spec[4],
                        useAccentTint = idx % 2 == 1,
                        accR = accR,
                        accG = accG,
                        accB = accB,
                    )
                }
            }
            PosterParticleEffect.EMBERS -> {
                val glowWash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f,
                        h * 0.60f,
                        0f,
                        h,
                        intArrayOf(
                            Color.TRANSPARENT,
                            Color.argb(44, 255, 112, 32),
                            Color.argb(88, 255, 70, 18),
                        ),
                        floatArrayOf(0f, 0.56f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawRect(0f, h * 0.60f, w, h, glowWash)

                val emberSpecs = listOf(
                    floatArrayOf(0.08f, 0.88f, 24f, 8f, 0.92f),
                    floatArrayOf(0.19f, 0.78f, 16f, -10f, 0.86f),
                    floatArrayOf(0.32f, 0.85f, 20f, 6f, 0.90f),
                    floatArrayOf(0.68f, 0.86f, 22f, -8f, 0.90f),
                    floatArrayOf(0.84f, 0.82f, 18f, 11f, 0.88f),
                    floatArrayOf(0.92f, 0.72f, 15f, -6f, 0.80f),
                    floatArrayOf(0.12f, 0.58f, 14f, 10f, 0.78f),
                    floatArrayOf(0.89f, 0.52f, 17f, -12f, 0.82f),
                    floatArrayOf(0.07f, 0.34f, 12f, 7f, 0.72f),
                    floatArrayOf(0.93f, 0.28f, 14f, -8f, 0.74f),
                    floatArrayOf(0.24f, 0.16f, 10f, 9f, 0.64f),
                    floatArrayOf(0.77f, 0.19f, 11f, -9f, 0.66f),
                    floatArrayOf(0.49f, 0.91f, 20f, 3f, 0.88f),
                    floatArrayOf(0.15f, 0.93f, 15f, -5f, 0.84f),
                    floatArrayOf(0.81f, 0.92f, 17f, 8f, 0.86f),
                )
                emberSpecs.forEachIndexed { idx, spec ->
                    drawFlameEmberVector(
                        canvas = canvas,
                        cx = spec[0] * w,
                        cy = spec[1] * h,
                        radius = spec[2] * s,
                        tiltDeg = spec[3],
                        alpha = spec[4],
                        hotCore = idx % 2 == 0,
                        scale = s,
                    )
                }
            }
            PosterParticleEffect.AURORA_BOKEH -> {
                val largePools = listOf(
                    floatArrayOf(0.16f, 0.20f, 128f, 0.14f),
                    floatArrayOf(0.85f, 0.34f, 142f, 0.12f),
                    floatArrayOf(0.22f, 0.78f, 136f, 0.13f),
                )
                largePools.forEachIndexed { idx, spec ->
                    val cx = spec[0] * w
                    val cy = spec[1] * h
                    val r = spec[2] * s
                    val cr = if (idx == 0) (accR + 220) / 2 else if (idx == 1) 140 else accR
                    val cg = if (idx == 0) (accG + 235) / 2 else if (idx == 1) 225 else (accG + 180) / 2
                    val cb = if (idx == 0) (accB + 255) / 2 else if (idx == 1) 255 else 255
                    val poolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            cx,
                            cy,
                            r.coerceAtLeast(3f),
                            intArrayOf(
                                Color.argb((spec[3] * 255f).roundToInt(), cr, cg, cb),
                                Color.TRANSPARENT,
                            ),
                            floatArrayOf(0f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    canvas.drawCircle(cx, cy, r, poolPaint)
                }

                val orbs = listOf(
                    floatArrayOf(0.12f, 0.14f, 44f, 0.34f),
                    floatArrayOf(0.88f, 0.18f, 54f, 0.30f),
                    floatArrayOf(0.07f, 0.50f, 38f, 0.28f),
                    floatArrayOf(0.92f, 0.56f, 48f, 0.32f),
                    floatArrayOf(0.17f, 0.82f, 52f, 0.34f),
                    floatArrayOf(0.83f, 0.81f, 42f, 0.32f),
                    floatArrayOf(0.48f, 0.09f, 32f, 0.26f),
                    floatArrayOf(0.51f, 0.89f, 36f, 0.28f),
                    floatArrayOf(0.25f, 0.32f, 22f, 0.36f),
                    floatArrayOf(0.75f, 0.37f, 24f, 0.34f),
                )
                orbs.forEachIndexed { idx, spec ->
                    val cx = spec[0] * w
                    val cy = spec[1] * h
                    val r = spec[2] * s
                    val a = spec[3]
                    val cr = if (idx % 2 == 0) (accR + 255) / 2 else 255
                    val cg = if (idx % 2 == 0) (accG + 255) / 2 else 248
                    val cb = if (idx % 2 == 0) (accB + 255) / 2 else 255
                    val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            cx,
                            cy,
                            r.coerceAtLeast(2f),
                            intArrayOf(
                                Color.argb((a * 255f).roundToInt(), cr, cg, cb),
                                Color.argb((a * 120f).roundToInt(), cr, cg, cb),
                                Color.TRANSPARENT,
                            ),
                            floatArrayOf(0f, 0.72f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    canvas.drawCircle(cx, cy, r, corePaint)
                    val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 2.1f * s
                        color = Color.argb((a * 220f).roundToInt().coerceIn(36, 150), 255, 255, 255)
                    }
                    canvas.drawCircle(cx, cy, r * 0.86f, rimPaint)
                    val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb((a * 195f).roundToInt().coerceIn(30, 125), 255, 255, 255)
                    }
                    canvas.drawCircle(cx - r * 0.28f, cy - r * 0.28f, r * 0.16f, glintPaint)
                }
            }
            PosterParticleEffect.LIGHT_LEAKS -> drawLightLeaks(canvas, w, h, s, accR, accG, accB)
            PosterParticleEffect.PRISM_SHARDS -> drawPrismShards(canvas, w, h, s, accR, accG, accB)
            PosterParticleEffect.FILM_GRAIN -> drawFilmGrain(canvas, w, h, s)
            PosterParticleEffect.NEON_BEAMS -> drawNeonBeams(canvas, w, h, s, accR, accG, accB)
            PosterParticleEffect.CONFETTI -> drawConfetti(canvas, w, h, s, accR, accG, accB)
        }
    }

    private fun drawVectorHeart(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        angleDeg: Float,
        alpha: Float,
        useAccentTint: Boolean,
        accR: Int,
        accG: Int,
        accB: Int,
    ) {
        val baseR = if (useAccentTint) ((accR + 255 * 2) / 3).coerceIn(190, 255) else 255
        val baseG = if (useAccentTint) ((accG + 175 * 2) / 3).coerceIn(130, 240) else 210
        val baseB = if (useAccentTint) ((accB + 205 * 2) / 3).coerceIn(160, 255) else 232
        val aGlow = (alpha * 120f).roundToInt().coerceIn(24, 155)
        val aStroke = (alpha * 238f).roundToInt().coerceIn(92, 248)

        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                (radius * 1.52f).coerceAtLeast(3f),
                intArrayOf(Color.argb(aGlow, baseR, baseG, baseB), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, radius * 1.52f, halo)

        canvas.withSave {
            translate(cx, cy)
            rotate(angleDeg)
            val r = radius * 0.85f
            val path = Path().apply {
                moveTo(0f, r * 0.86f)
                cubicTo(-r * 1.25f, r * 0.16f, -r * 1.15f, -r * 0.88f, -r * 0.36f, -r * 0.88f)
                cubicTo(-r * 0.08f, -r * 0.88f, 0f, -r * 0.56f, 0f, -r * 0.42f)
                cubicTo(0f, -r * 0.56f, r * 0.08f, -r * 0.88f, r * 0.36f, -r * 0.88f)
                cubicTo(r * 1.15f, -r * 0.88f, r * 1.25f, r * 0.16f, 0f, r * 0.86f)
                close()
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    -r,
                    -r,
                    r,
                    r,
                    intArrayOf(
                        Color.argb((alpha * 136f).roundToInt().coerceIn(32, 160), 255, 255, 255),
                        Color.argb((alpha * 86f).roundToInt().coerceIn(24, 120), baseR, baseG, baseB),
                        Color.argb((alpha * 54f).roundToInt().coerceIn(18, 86), baseR, (baseG * 0.85f).roundToInt(), baseB),
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (radius * 0.11f).coerceIn(1.2f, 4.2f)
                strokeJoin = Paint.Join.ROUND
                color = Color.argb(aStroke, 255, minOf(255, baseG + 30), minOf(255, baseB + 15))
            }
            drawPath(path, fillPaint)
            drawPath(path, strokePaint)
            val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((alpha * 210f).roundToInt().coerceIn(45, 220), 255, 255, 255)
            }
            drawCircle(-r * 0.46f, -r * 0.44f, (r * 0.12f).coerceAtLeast(1.2f), specularPaint)
        }
    }

    private fun drawFlameEmberVector(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        tiltDeg: Float,
        alpha: Float,
        hotCore: Boolean,
        scale: Float,
    ) {
        val haloR = (radius * 2.25f).coerceAtLeast(4f)
        val aHalo = (alpha * 140f).roundToInt().coerceIn(32, 172)
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                haloR,
                intArrayOf(
                    Color.argb((alpha * 110f).roundToInt().coerceIn(28, 130), 255, 212, 120),
                    Color.argb(aHalo, 255, if (hotCore) 152 else 96, 26),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, haloR, haloPaint)

        canvas.withSave {
            translate(cx, cy)
            rotate(tiltDeg)
            val wispH = radius * 1.25f
            val wispW = radius * 0.42f
            val path = Path().apply {
                moveTo(0f, -wispH)
                quadTo(wispW * 1.3f, -wispH * 0.10f, 0f, wispH * 0.72f)
                quadTo(-wispW * 1.3f, -wispH * 0.10f, 0f, -wispH)
                close()
            }
            val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    0f,
                    -wispH,
                    0f,
                    wispH * 0.72f,
                    intArrayOf(
                        Color.argb((alpha * 245f).roundToInt().coerceIn(80, 255), 255, 245, 196),
                        Color.argb((alpha * 225f).roundToInt().coerceIn(70, 240), 255, 138, 34),
                        Color.argb((alpha * 180f).roundToInt().coerceIn(50, 210), 255, 64, 18),
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            drawPath(path, sparkPaint)

            if (radius >= 16f * scale) {
                val tailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((alpha * 165f).roundToInt().coerceIn(30, 185), 255, 178, 72)
                }
                drawCircle(wispW * 0.25f, wispH * 1.05f, (radius * 0.13f).coerceAtLeast(1.4f), tailPaint)
                drawCircle(-wispW * 0.18f, wispH * 1.42f, (radius * 0.09f).coerceAtLeast(1.1f), tailPaint)
            }
        }
    }

    internal fun drawSparkleStar(canvas: Canvas, cx: Float, cy: Float, radius: Float, colorArgb: Int) {
        val alpha = Color.alpha(colorArgb).coerceAtLeast(90)
        val r = Color.red(colorArgb)
        val g = Color.green(colorArgb)
        val b = Color.blue(colorArgb)

        val outerBloom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                (radius * 1.42f).coerceAtLeast(2.5f),
                intArrayOf(
                    Color.argb((alpha * 0.48f).roundToInt(), 255, 255, 255),
                    Color.argb((alpha * 0.24f).roundToInt(), r, g, b),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, radius * 1.42f, outerBloom)

        val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            style = Paint.Style.FILL
        }
        val inner = radius * 0.14f
        val starPath = Path().apply {
            moveTo(cx, cy - radius)
            quadTo(cx, cy, cx + inner, cy - inner)
            lineTo(cx + radius, cy)
            quadTo(cx, cy, cx + inner, cy + inner)
            lineTo(cx, cy + radius)
            quadTo(cx, cy, cx - inner, cy + inner)
            lineTo(cx - radius, cy)
            quadTo(cx, cy, cx - inner, cy - inner)
            close()
        }
        canvas.drawPath(starPath, starPaint)

        if (radius >= 9f) {
            val diag = radius * 0.36f
            val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((alpha * 0.56f).roundToInt(), 255, 255, 255)
                strokeWidth = (radius * 0.07f).coerceIn(0.9f, 2.2f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(cx - diag, cy - diag, cx + diag, cy + diag, crossPaint)
            canvas.drawLine(cx - diag, cy + diag, cx + diag, cy - diag, crossPaint)
        }

        val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                (radius * 0.40f).coerceAtLeast(1.5f),
                intArrayOf(
                    Color.argb(245, 255, 255, 255),
                    Color.argb((alpha * 0.55f).roundToInt(), r, g, b),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, radius * 0.40f, corePaint)
    }

    private fun drawLightLeaks(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
    ) {
        val warmLeak = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.04f,
                h * 0.06f,
                (w * 0.78f).coerceAtLeast(20f),
                intArrayOf(
                    Color.argb(122, 255, 118, 46),
                    Color.argb(72, 255, 178, 92),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, warmLeak)

        val sideBand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                w,
                h * 0.14f,
                w * 0.45f,
                h * 0.82f,
                intArrayOf(
                    Color.argb(104, 255, 58, 122),
                    Color.argb(56, (accR + 255) / 2, (accG + 140) / 2, (accB + 210) / 2),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(w * 0.40f, h * 0.10f, w, h * 0.90f, sideBand)

        val bottomSpot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.88f,
                h * 0.88f,
                (w * 0.56f).coerceAtLeast(20f),
                intArrayOf(
                    Color.argb(96, 255, 184, 108),
                    Color.argb(40, 255, 96, 64),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, h * 0.4f, w, h, bottomSpot)

        val streakY = h * 0.18f
        val streakH = 16f * s
        val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                streakY,
                w,
                streakY,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(92, 255, 224, 178),
                    Color.argb(46, 255, 150, 110),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.25f, 0.65f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, streakY - streakH, w, streakY + streakH, streakPaint)
    }

    private fun drawPrismShards(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
    ) {
        val shardSpecs = listOf(
            floatArrayOf(0.08f, 0.14f, 118f, 24f),
            floatArrayOf(0.89f, 0.17f, 134f, -32f),
            floatArrayOf(0.06f, 0.52f, 92f, 48f),
            floatArrayOf(0.93f, 0.56f, 104f, -54f),
            floatArrayOf(0.14f, 0.86f, 128f, -18f),
            floatArrayOf(0.84f, 0.87f, 112f, 28f),
            floatArrayOf(0.52f, 0.07f, 84f, 12f),
        )
        shardSpecs.forEachIndexed { idx, spec ->
            val cx = spec[0] * w
            val cy = spec[1] * h
            val size = spec[2] * s
            val angle = spec[3]
            canvas.withSave {
                translate(cx, cy)
                rotate(angle)
                val path = Path().apply {
                    moveTo(0f, -size)
                    lineTo(size * 0.52f, size * 0.36f)
                    lineTo(-size * 0.38f, size * 0.72f)
                    close()
                }
                val colA = if (idx % 2 == 0) Color.argb(72, 0, 229, 255) else Color.argb(70, 255, 88, 210)
                val colB = Color.argb(66, (accR + 255) / 2, (accG + 230) / 2, (accB + 255) / 2)
                val colC = if (idx % 2 == 0) Color.argb(56, 255, 214, 102) else Color.argb(58, 94, 242, 200)
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        -size * 0.4f,
                        -size,
                        size * 0.52f,
                        size * 0.72f,
                        intArrayOf(colA, colB, colC),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = (2.0f * s).coerceAtLeast(0.8f)
                    color = Color.argb(148, 255, 255, 255)
                }
                drawPath(path, fill)
                drawLine(0f, -size, size * 0.52f, size * 0.36f, rim)
                drawLine(0f, -size, -size * 0.38f, size * 0.72f, Paint(rim).apply { color = Color.argb(82, 255, 255, 255) })
            }
        }
    }

    private fun drawFilmGrain(canvas: Canvas, w: Float, h: Float, s: Float) {
        val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f,
                h * 0.5f,
                (maxOf(w, h) * 0.72f).coerceAtLeast(20f),
                intArrayOf(Color.TRANSPARENT, Color.argb(24, 18, 14, 10), Color.argb(82, 8, 6, 4)),
                floatArrayOf(0.45f, 0.78f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, vigPaint)

        val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        var seed = 0x5F3759DF
        for (i in 0 until 340) {
            seed = seed * 1664525 + 1013904223
            val rx = ((seed ushr 16) and 0x7FFF) / 32767f
            seed = seed * 1664525 + 1013904223
            val ry = ((seed ushr 16) and 0x7FFF) / 32767f
            seed = seed * 1664525 + 1013904223
            val variant = (seed ushr 16) and 0xFF
            val gx = rx * w
            val gy = ry * h
            val gr = (1.05f + (variant % 5) * 0.28f) * s
            grainPaint.color = if (variant % 2 == 0) {
                Color.argb(26 + (variant % 28), 246, 238, 224)
            } else {
                Color.argb(28 + (variant % 30), 12, 10, 8)
            }
            canvas.drawCircle(gx, gy, gr, grainPaint)
        }

        val scratchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(26, 255, 248, 235)
            strokeWidth = (1.1f * s).coerceAtLeast(0.7f)
        }
        canvas.drawLine(w * 0.09f, h * 0.04f, w * 0.092f, h * 0.56f, scratchPaint)
        canvas.drawLine(w * 0.91f, h * 0.28f, w * 0.908f, h * 0.92f, scratchPaint)
        canvas.drawLine(w * 0.14f, h * 0.64f, w * 0.141f, h * 0.95f, scratchPaint)
    }

    private fun drawNeonBeams(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
    ) {
        data class BeamSpec(
            val x1Frac: Float,
            val y1Frac: Float,
            val angleDeg: Float,
            val beamWidth: Float,
            val r: Int,
            val g: Int,
            val b: Int,
        )

        val beams = listOf(
            BeamSpec(0.18f, -0.05f, 28f, 118f, accR, accG, accB),
            BeamSpec(0.86f, -0.05f, -34f, 104f, 0, 229, 255),
            BeamSpec(-0.05f, 0.72f, -22f, 92f, 255, 58, 178),
            BeamSpec(0.72f, 1.05f, 152f, 110f, (accR + 255) / 2, (accG + 220) / 2, 255),
        )
        val diagLen = maxOf(w, h) * 1.55f
        beams.forEach { b ->
            val ox = b.x1Frac * w
            val oy = b.y1Frac * h
            val bw = b.beamWidth * s
            canvas.withSave {
                translate(ox, oy)
                rotate(b.angleDeg)
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        -bw,
                        0f,
                        bw,
                        0f,
                        intArrayOf(
                            Color.TRANSPARENT,
                            Color.argb(58, b.r, b.g, b.b),
                            Color.argb(115, minOf(255, b.r + 80), minOf(255, b.g + 80), minOf(255, b.b + 80)),
                            Color.argb(58, b.r, b.g, b.b),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 0.34f, 0.5f, 0.66f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                drawRect(-bw, 0f, bw, diagLen, fill)
                val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(148, 255, 255, 255)
                    strokeWidth = (2.4f * s).coerceAtLeast(0.8f)
                }
                drawLine(0f, 0f, 0f, diagLen, core)
            }
        }
    }

    private fun drawConfetti(
        canvas: Canvas,
        w: Float,
        h: Float,
        s: Float,
        accR: Int,
        accG: Int,
        accB: Int,
    ) {
        val palette = intArrayOf(
            Color.rgb(accR, accG, accB),
            Color.rgb(255, 209, 102),
            Color.rgb(255, 94, 126),
            Color.rgb(94, 242, 200),
            Color.rgb(245, 247, 252),
        )
        val pieces = listOf(
            floatArrayOf(0.08f, 0.11f, 22f, 28f, 0f),
            floatArrayOf(0.20f, 0.08f, 16f, -36f, 1f),
            floatArrayOf(0.86f, 0.12f, 24f, -24f, 2f),
            floatArrayOf(0.93f, 0.24f, 15f, 44f, 3f),
            floatArrayOf(0.06f, 0.36f, 18f, -48f, 4f),
            floatArrayOf(0.14f, 0.54f, 20f, 19f, 1f),
            floatArrayOf(0.90f, 0.49f, 22f, -32f, 0f),
            floatArrayOf(0.88f, 0.69f, 17f, 52f, 3f),
            floatArrayOf(0.11f, 0.77f, 24f, -15f, 2f),
            floatArrayOf(0.24f, 0.89f, 19f, 38f, 0f),
            floatArrayOf(0.49f, 0.07f, 18f, -18f, 3f),
            floatArrayOf(0.68f, 0.90f, 22f, 27f, 1f),
            floatArrayOf(0.82f, 0.86f, 16f, -42f, 4f),
            floatArrayOf(0.36f, 0.93f, 15f, 64f, 2f),
        )
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.4f * s).coerceAtLeast(0.7f)
            color = Color.argb(128, 255, 255, 255)
        }
        pieces.forEachIndexed { idx, spec ->
            val cx = spec[0] * w
            val cy = spec[1] * h
            val sz = spec[2] * s
            val angle = spec[3]
            val col = palette[idx % palette.size]
            fillPaint.color = Color.argb(218, Color.red(col), Color.green(col), Color.blue(col))
            canvas.withSave {
                translate(cx, cy)
                rotate(angle)
                if (idx % 3 == 0) {
                    drawCircle(0f, 0f, sz * 0.36f, fillPaint)
                    drawCircle(0f, 0f, sz * 0.36f, rimPaint)
                } else {
                    val rect = RectF(-sz * 0.56f, -sz * 0.25f, sz * 0.56f, sz * 0.25f)
                    drawRoundRect(rect, sz * 0.14f, sz * 0.14f, fillPaint)
                    drawRoundRect(rect, sz * 0.14f, sz * 0.14f, rimPaint)
                }
            }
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
            ShareCardStyle.LIQUID_GLASS -> {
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
        val isLiquid = style == ShareCardStyle.LIQUID_GLASS
        val cardPath = Path().apply {
            addRoundRect(cardRect, corner, corner, Path.Direction.CW)
        }
        if (isLiquid) {
            val shadowRect = RectF(cardRect).apply { offset(0f, 14f) }
            val dropShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(115, 0, 0, 0)
                maskFilter = BlurMaskFilter(36f, BlurMaskFilter.Blur.NORMAL)
            }
            canvas.drawRoundRect(shadowRect, corner, corner, dropShadowPaint)
        }

        if (backdropBmp != null && isLiquid) {
            val glassCardBmp = buildLiquidGlassCardBitmap(
                backdropBmp = backdropBmp,
                cardRect = cardRect,
                cornerRadius = corner,
                glassTintArgb = shade.glassTint.toArgb(),
                sharpDiagonals = sharpDiagonals,
            )
            canvas.withSave {
                clipPath(cardPath)
                drawBitmap(glassCardBmp, null, cardRect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
            glassCardBmp.recycle()
        } else {
            val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = when (style) {
                    ShareCardStyle.AMOLED -> Color.argb(255, 13, 13, 17)
                    ShareCardStyle.LIQUID_GLASS -> Color.argb(185, 18, 22, 34)
                    ShareCardStyle.ADAPTIVE_GRADIENT -> Color.argb(122, 8, 9, 14)
                }
            }
            canvas.drawRoundRect(cardRect, corner, corner, cardFill)
        }

        drawCardSpecBorder(canvas, cardRect, corner, isLiquid = isLiquid, style = style)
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
    ): Bitmap {
        val margin = 144
        val cropL = (cardRect.left - margin).roundToInt().coerceIn(0, backdropBmp.width - 2)
        val cropT = (cardRect.top - margin).roundToInt().coerceIn(0, backdropBmp.height - 2)
        val cropR = (cardRect.right + margin).roundToInt().coerceIn(cropL + 2, backdropBmp.width)
        val cropB = (cardRect.bottom + margin).roundToInt().coerceIn(cropT + 2, backdropBmp.height)
        val srcW = (cropR - cropL).coerceAtLeast(2)
        val srcH = (cropB - cropT).coerceAtLeast(2)

        val rawCrop = Bitmap.createBitmap(backdropBmp, cropL, cropT, srcW, srcH)
        val blurredCrop = buildVibratedGaussianCrop(rawCrop, radius = blurRadius, saturation = 1.56f)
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
        // Mirror main Navigation Pill optical band (~24dp meniscus bezel) and clean perimeter dispersion
        // without diagonal knife seams or over-pulling tall card centers into vertical stripes.
        val refractionHeight = min(cardW * 0.088f, minHalf * 0.62f).coerceIn(28f, 84f)
        val refractionAmount = min(cardW * 0.075f, minHalf * 0.56f).coerceIn(24f, 68f)
        val dispersion = 0.85f
        val circleMaxC = 0.945f
        val circleNorm = 1f - sqrt(1f - circleMaxC * circleMaxC)
        val invHalfW = 1f / halfW
        val invHalfH = 1f / halfH
        val maxSrcX = (srcW - 2).coerceAtLeast(0)
        val maxSrcY = (srcH - 2).coerceAtLeast(0)
        val boxRatio = if (sharpDiagonals) 0f else ((minHalf - r) / max(minHalf * 0.35f, 1f)).coerceIn(0f, 1f)
        val smoothBand = max(minHalf * 0.65f, 44f)
        val domeScaleX = 0.068f * min(halfW, 420f) / halfW
        val domeScaleY = 0.24f * min(halfH, 110f) / halfH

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

        val anchorA = 0.14f
        val anchorR = (0.04f + (Color.red(glassTintArgb) / 255f) * 0.10f) * 255f
        val anchorG = (0.06f + (Color.green(glassTintArgb) / 255f) * 0.10f) * 255f
        val anchorB = (0.10f + (Color.blue(glassTintArgb) / 255f) * 0.10f) * 255f
        val frostA = 0.03f

        for (py in 0 until cardH) {
            val cy = py - halfH
            val ay = abs(cy)
            val aspectY = cy * invHalfH
            val tY = py.toFloat() / cardH.toFloat()
            val sheenA = when {
                tY < 0.38f -> 0.15f * (1f - tY / 0.38f)
                tY > 0.75f -> 0.06f * ((tY - 0.75f) / 0.25f)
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
                val combinedCurve = fullSurfaceCurve * 0.34f + rimCurve * 0.66f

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
                val dispMag = (dispStrength * (refractionAmount * 0.20f + 5.0f)).coerceAtMost(14f)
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

                red = red * (1f - frostA) + 246f * frostA
                green = green * (1f - frostA) + 249f * frostA
                blue = blue * (1f - frostA) + 255f * frostA

                if (sheenA > 0f) {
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
    ) {
        val accent = shade.accent.toArgb()
        val isLiquid = style == ShareCardStyle.LIQUID_GLASS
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
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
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
