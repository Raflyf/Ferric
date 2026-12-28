package dev.livelydesk.ferric.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Surface
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import dev.livelydesk.ferric.core.runCatchingCancelSafe
import dev.livelydesk.ferric.ui.theme.CoverShadeColors
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.ferric_mobile_ffi.FfiTrack

object ShareVideoRenderer {
    private const val VIDEO_FPS = 30
    private const val SAMPLE_RATE = 48_000
    private const val AUDIO_CHANNELS = 2
    private const val AUDIO_BITRATE = 192_000

    suspend fun renderAndShareMp4(
        context: Context,
        track: FfiTrack,
        timedLines: List<Pair<Long, String>>,
        isSynced: Boolean,
        lyricsOffsetMs: Long,
        startTimeMs: Long,
        durationSec: Int,
        aspect: ShareCardAspect,
        style: ShareCardStyle,
        videoLayout: ShareVideoLayout,
        coverShade: CoverShadeColors,
        fontFamilyName: String = "DM Sans",
        editorialMode: Boolean = false,
        showWatermark: Boolean = true,
        customBackgroundUri: Uri? = null,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
        cardScale: Float = 1f,
        cardTiltXDeg: Float = 0f,
        cardTiltYDeg: Float = 0f,
        cardRotationDeg: Float = 0f,
        frameOverlay: PosterParticleEffect = PosterParticleEffect.NONE,
        overlayIntensity: Float = 0.85f,
        audioWavFile: File,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatchingCancelSafe {
            val outFile = renderToCacheMp4(
                context = context,
                track = track,
                timedLines = timedLines,
                isSynced = isSynced,
                lyricsOffsetMs = lyricsOffsetMs,
                startTimeMs = startTimeMs,
                durationSec = durationSec,
                aspect = aspect,
                style = style,
                videoLayout = videoLayout,
                coverShade = coverShade,
                fontFamilyName = fontFamilyName,
                editorialMode = editorialMode,
                showWatermark = showWatermark,
                customBackgroundUri = customBackgroundUri,
                bgOffsetX = bgOffsetX,
                bgOffsetY = bgOffsetY,
                bgScale = bgScale,
                cardScale = cardScale,
                cardTiltXDeg = cardTiltXDeg,
                cardTiltYDeg = cardTiltYDeg,
                cardRotationDeg = cardRotationDeg,
                frameOverlay = frameOverlay,
                overlayIntensity = overlayIntensity,
                audioWavFile = audioWavFile,
                onProgress = onProgress,
            )
            ShareCardRenderer.launchShareFileIntent(
                context = context,
                file = outFile,
                mimeType = "video/mp4",
                chooserTitle = "Share Lyric Video",
                shareText = "${track.title} - ${track.artist}",
                clipLabel = "Ferric Lyric Video",
            )
            outFile
        }
    }

    suspend fun saveToGalleryMp4(
        context: Context,
        track: FfiTrack,
        timedLines: List<Pair<Long, String>>,
        isSynced: Boolean,
        lyricsOffsetMs: Long,
        startTimeMs: Long,
        durationSec: Int,
        aspect: ShareCardAspect,
        style: ShareCardStyle,
        videoLayout: ShareVideoLayout,
        coverShade: CoverShadeColors,
        fontFamilyName: String = "DM Sans",
        editorialMode: Boolean = false,
        showWatermark: Boolean = true,
        customBackgroundUri: Uri? = null,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
        cardScale: Float = 1f,
        cardTiltXDeg: Float = 0f,
        cardTiltYDeg: Float = 0f,
        cardRotationDeg: Float = 0f,
        frameOverlay: PosterParticleEffect = PosterParticleEffect.NONE,
        overlayIntensity: Float = 0.85f,
        audioWavFile: File,
        onProgress: (Float) -> Unit = {},
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancelSafe {
            val outFile = renderToCacheMp4(
                context = context,
                track = track,
                timedLines = timedLines,
                isSynced = isSynced,
                lyricsOffsetMs = lyricsOffsetMs,
                startTimeMs = startTimeMs,
                durationSec = durationSec,
                aspect = aspect,
                style = style,
                videoLayout = videoLayout,
                coverShade = coverShade,
                fontFamilyName = fontFamilyName,
                editorialMode = editorialMode,
                showWatermark = showWatermark,
                customBackgroundUri = customBackgroundUri,
                bgOffsetX = bgOffsetX,
                bgOffsetY = bgOffsetY,
                bgScale = bgScale,
                cardScale = cardScale,
                cardTiltXDeg = cardTiltXDeg,
                cardTiltYDeg = cardTiltYDeg,
                cardRotationDeg = cardRotationDeg,
                frameOverlay = frameOverlay,
                overlayIntensity = overlayIntensity,
                audioWavFile = audioWavFile,
                onProgress = onProgress,
            )
            ShareCardRenderer.saveFileToGallery(
                context = context,
                sourceFile = outFile,
                fileName = ShareCardRenderer.buildExportFileName(track.title, "mp4"),
                mimeType = "video/mp4",
                isVideo = true,
            )
        }
    }

    private suspend fun renderToCacheMp4(
        context: Context,
        track: FfiTrack,
        timedLines: List<Pair<Long, String>>,
        isSynced: Boolean,
        lyricsOffsetMs: Long,
        startTimeMs: Long,
        durationSec: Int,
        aspect: ShareCardAspect,
        style: ShareCardStyle,
        videoLayout: ShareVideoLayout,
        coverShade: CoverShadeColors,
        fontFamilyName: String,
        editorialMode: Boolean,
        showWatermark: Boolean,
        customBackgroundUri: Uri?,
        bgOffsetX: Float = 0f,
        bgOffsetY: Float = 0f,
        bgScale: Float = 1f,
        cardScale: Float = 1f,
        cardTiltXDeg: Float = 0f,
        cardTiltYDeg: Float = 0f,
        cardRotationDeg: Float = 0f,
        frameOverlay: PosterParticleEffect = PosterParticleEffect.NONE,
        overlayIntensity: Float = 0.85f,
        audioWavFile: File,
        onProgress: (Float) -> Unit,
    ): File {
        val w = if (aspect == ShareCardAspect.STORY_9_16) 720 else 720
        val h = if (aspect == ShareCardAspect.STORY_9_16) 1280 else 720
        val clampedDurSec = durationSec.coerceIn(10, 60)
        val durationMs = clampedDurSec * 1_000L

        val boldTypeface = ShareCardRenderer.resolveCardTypeface(context, fontFamilyName, editorialMode)
        val regularTypeface = Typeface.create(boldTypeface, Typeface.NORMAL)

        val cues = ShareLyricsChoreographer.normalizeTimedCues(
            rawTimedLines = timedLines,
            isSynced = isSynced,
            offsetMs = lyricsOffsetMs,
            track = track,
            clipStartMs = startTimeMs,
            clipDurationMs = durationMs,
        )

        val isStory = h > w
        val effectiveLayout = videoLayout
        val pad = 52f
        val cardLeft = pad
        val cardRight = w - pad
        val innerX = cardLeft + 38f
        val innerW = (cardRight - cardLeft - 76f).toInt().coerceAtLeast(180)
        val artSize = if (isStory) 94f else 84f
        val textStartX = innerX + artSize + 20f
        val headerW = (cardRight - 38f - textStartX).toInt().coerceAtLeast(120)
        val isLiquid = style == ShareCardStyle.LIQUID_GLASS || style == ShareCardStyle.FROSTED
        val accent = coverShade.accent.toArgb()

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 27f
            typeface = boldTypeface
            if (isLiquid) setShadowLayer(4f, 0f, 1.5f, Color.argb(130, 0, 0, 0))
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 224, 229, 240)
            textSize = 20f
            typeface = regularTypeface
            if (isLiquid) setShadowLayer(3.5f, 0f, 1.5f, Color.argb(120, 0, 0, 0))
        }
        val titleLayout = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titlePaint, headerW)
            .setMaxLines(2)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
        val artistLayout = StaticLayout.Builder.obtain(track.artist, 0, track.artist.length, artistPaint, headerW)
            .setMaxLines(1)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
        val headerHeight = maxOf(artSize, titleLayout.height + artistLayout.height + 10f)

        val footerControlsH = if (effectiveLayout == ShareVideoLayout.PLAYER_LYRICS) {
            if (isStory) 184f else 156f
        } else {
            36f
        }
        // Lock to fixed taller portrait card size so card height never jumps across lyric lines.
        val totalCardH = if (isStory) {
            810f.coerceAtMost(h - 154f)
        } else {
            (if (showWatermark) 556f else 606f).coerceAtMost(h - 92f)
        }
        val cardTop = when {
            isStory && showWatermark -> ((h - totalCardH) * 0.5f - 18f).coerceAtLeast(56f)
            !isStory && showWatermark -> ((h - 68f - totalCardH) * 0.5f + 8f).coerceAtLeast(32f)
            else -> (h - totalCardH) * 0.5f
        }
        val cardBottom = cardTop + totalCardH
        val effCardScale = cardScale.coerceIn(0.65f, 1.05f)
        val rawCenterX = (cardLeft + cardRight) * 0.5f
        val rawCenterY = (cardTop + cardBottom) * 0.5f
        val scaledCardRect = RectF(
            rawCenterX - (cardRight - cardLeft) * 0.5f * effCardScale,
            rawCenterY - (cardBottom - cardTop) * 0.5f * effCardScale,
            rawCenterX + (cardRight - cardLeft) * 0.5f * effCardScale,
            rawCenterY + (cardBottom - cardTop) * 0.5f * effCardScale,
        )
        val corner = (if (isLiquid) 48f else 34f) * effCardScale

        // Pre-render the entire static stage once per export (eliminates per-frame Gaussian & shader math).
        val has3dCardTransform = abs(cardTiltXDeg) > 0.05f || abs(cardTiltYDeg) > 0.05f || abs(cardRotationDeg) > 0.05f
        val card3dMatrix = if (has3dCardTransform) {
            ShareCardRenderer.build3dPerspectiveMatrix(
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

        val staticStage = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            var artBitmap: Bitmap? = null
            var customBgBitmap: Bitmap? = null
            try {
                artBitmap = ShareCardRenderer.fetchBitmap(context, track.thumbnailUrl, maxSize = 512)
                customBgBitmap = if (customBackgroundUri != null) {
                    ShareCardRenderer.fetchBitmap(context, customBackgroundUri, maxSize = 1440)
                } else {
                    null
                }
                val staticCanvas = Canvas(staticStage)
                val backdropBmp = if (isLiquid) createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
                try {
                    ShareCardRenderer.drawShareBackdrop(
                        canvas = backdropBmp?.let { Canvas(it) } ?: staticCanvas,
                        w = w,
                        h = h,
                        style = style,
                        shade = coverShade,
                        backdropBitmap = customBgBitmap ?: artBitmap,
                        hasCustomBackground = customBgBitmap != null,
                        bgOffsetX = if (customBgBitmap != null) bgOffsetX else 0f,
                        bgOffsetY = if (customBgBitmap != null) bgOffsetY else 0f,
                        bgScale = if (customBgBitmap != null) bgScale else 1f,
                    )
                    if (backdropBmp != null) {
                        staticCanvas.drawBitmap(backdropBmp, 0f, 0f, null)
                    }
                    staticCanvas.withSave {
                        if (card3dMatrix != null) {
                            concat(card3dMatrix)
                            ShareCardRenderer.draw3dGlassExtrusionRim(
                                canvas = this,
                                rect = scaledCardRect,
                                corner = corner,
                                tiltXDeg = cardTiltXDeg,
                                tiltYDeg = cardTiltYDeg,
                                isLiquid = isLiquid,
                            )
                        }
                        ShareCardRenderer.drawShareCardShell(
                            canvas = this,
                            cardRect = scaledCardRect,
                            corner = corner,
                            style = style,
                            backdropBmp = backdropBmp,
                            shade = coverShade,
                            sharpDiagonals = false,
                            cardTransformMatrix = card3dMatrix,
                        )
                        ShareCardRenderer.draw3dCardDynamicSpecular(this, scaledCardRect, corner, cardTiltXDeg, cardTiltYDeg)
                    }
                } finally {
                    backdropBmp?.recycle()
                }

                staticCanvas.save()
                if (card3dMatrix != null) {
                    staticCanvas.concat(card3dMatrix)
                }
                if (effCardScale != 1f) {
                    staticCanvas.scale(effCardScale, effCardScale, rawCenterX, rawCenterY)
                }
                val headerY = cardTop + 38f
                ShareCardRenderer.drawRoundedArtwork(
                    canvas = staticCanvas,
                    rect = RectF(innerX, headerY, innerX + artSize, headerY + artSize),
                    corner = 16f,
                    artBitmap = artBitmap,
                    fallbackColorArgb = accent,
                )
                staticCanvas.withTranslation(textStartX, headerY + 6f) { titleLayout.draw(this) }
                staticCanvas.withTranslation(textStartX, headerY + 10f + titleLayout.height) { artistLayout.draw(this) }
                staticCanvas.restore()

                if (frameOverlay != PosterParticleEffect.NONE) {
                    ShareCardRenderer.drawPosterParticleEffects(
                        canvas = staticCanvas,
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
                        (h - 54f).coerceAtLeast(scaledBottom + 32f)
                    } else {
                        ((scaledBottom + h) * 0.5f).coerceIn(scaledBottom + 24f, h - 28f)
                    }
                    ShareCardRenderer.drawOutsideWatermark(
                        context = context,
                        canvas = staticCanvas,
                        w = w,
                        wmCenterY = wmCenterY,
                        scale = 0.72f,
                    )
                }
            } finally {
                runCatching { artBitmap?.recycle() }
                runCatching { customBgBitmap?.recycle() }
            }
            val headerY = cardTop + 38f

            val outDir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
            val staleCutoff = System.currentTimeMillis() - 120_000L
            outDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("ferric_video_card") && f.name.endsWith(".mp4") && f.lastModified() < staleCutoff) {
                    runCatching { f.delete() }
                }
            }
            val outFile = File(outDir, "ferric_video_card_${System.currentTimeMillis()}.mp4")
            if (outFile.exists()) outFile.delete()

            val wavHeader = parseWavHeader(audioWavFile)
            val totalFrames = (clampedDurSec * VIDEO_FPS).coerceAtLeast(1)
            val lyricsClipRect = RectF(
                innerX,
                headerY + headerHeight + 24f,
                cardRight - 38f,
                cardBottom - footerControlsH,
            )
            val trackDurMs = track.durationMs.toLong().coerceAtLeast(startTimeMs + durationMs)
            val callerCtx = kotlinx.coroutines.currentCoroutineContext()

            encodeVideoAndAudioToMp4(
                outFile = outFile,
                width = w,
                height = h,
                totalFrames = totalFrames,
                audioWavFile = audioWavFile,
                wavHeader = wavHeader,
                shouldCancel = { !kotlinx.coroutines.Job.let { callerCtx[it]?.isActive ?: true } },
                drawFrameAtIndex = { frameCanvas, frameIdx ->
                    val elapsedMs = (frameIdx * 1_000L) / VIDEO_FPS
                    val timelinePosMs = startTimeMs + elapsedMs
                    frameCanvas.drawBitmap(staticStage, 0f, 0f, null)
                    frameCanvas.save()
                    if (card3dMatrix != null) {
                        frameCanvas.concat(card3dMatrix)
                    }
                    if (effCardScale != 1f) {
                        frameCanvas.scale(effCardScale, effCardScale, rawCenterX, rawCenterY)
                    }
                    drawAnimatedLyricsFrame(
                        canvas = frameCanvas,
                        clipRect = lyricsClipRect,
                        cues = cues,
                        timelinePosMs = timelinePosMs,
                        boldTypeface = boldTypeface,
                        regularTypeface = regularTypeface,
                        isStory = isStory,
                        isPlayerVariant = effectiveLayout == ShareVideoLayout.PLAYER_LYRICS,
                    )
                    if (effectiveLayout == ShareVideoLayout.PLAYER_LYRICS) {
                        drawPlayerTransportFooter(
                            canvas = frameCanvas,
                            innerX = innerX,
                            rightX = cardRight - 38f,
                            cardBottom = cardBottom,
                            currentPosMs = timelinePosMs,
                            totalDurationMs = trackDurMs,
                            typeface = regularTypeface,
                            isStory = isStory,
                        )
                    }
                    frameCanvas.restore()
                    onProgress((frameIdx + 1).toFloat() / totalFrames.toFloat())
                },
            )
            return outFile
        } finally {
            staticStage.recycle()
        }
    }

    private fun drawAnimatedLyricsFrame(
        canvas: Canvas,
        clipRect: RectF,
        cues: List<TimedLyricCue>,
        timelinePosMs: Long,
        boldTypeface: Typeface,
        regularTypeface: Typeface,
        isStory: Boolean,
        isPlayerVariant: Boolean,
    ) {
        val window = ShareLyricsChoreographer.evaluateAt(cues, timelinePosMs)
        if (window.cues.isEmpty()) return

        val widthPx = clipRect.width().roundToInt().coerceAtLeast(120)
        val idx = window.activeIdx
        val t = window.transitionT
        val smoothT = (t * t * (3f - 2f * t)).coerceIn(0f, 1f)
        val longestText = window.cues.maxByOrNull { it.text.length }?.text.orEmpty()

        // Lock ONE consistent font size & bold layout across all lines so wrapping never reflows
        // or jitters vertically as the highlight slides through long multi-line verses.
        var baseSize = if (isPlayerVariant) {
            if (isStory) 39f else 32f
        } else {
            if (isStory) 43f else 37f
        }
        val maxLongestH = clipRect.height() * 0.44f
        while (baseSize > 23f && longestText.isNotEmpty()) {
            val probePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = baseSize
                typeface = boldTypeface
            }
            val probeLayout = StaticLayout.Builder.obtain(longestText, 0, longestText.length, probePaint, widthPx)
                .setLineSpacing(4f, 1.06f)
                .build()
            if (probeLayout.height <= maxLongestH) break
            baseSize *= 0.88f
        }
        val lineGap = if (isStory) 22f else 16f

        val visibleIndices = (-2..3).map { idx + it }.filter { it in window.cues.indices }
        val clipPath = Path().apply { addRect(clipRect, Path.Direction.CW) }

        canvas.withSave {
            clipPath(clipPath)
            val anchorCenterY = clipRect.centerY()
            val slotOffsets = FloatArray(visibleIndices.size)
            val layouts = ArrayList<StaticLayout>(visibleIndices.size)
            val emphases = FloatArray(visibleIndices.size)

            visibleIndices.forEachIndexed { slot, posIdx ->
                val rel = posIdx - idx
                val text = window.cues[posIdx].text
                val emphasis = when {
                    rel == 0 -> smoothT
                    rel == -1 -> 1f - smoothT
                    else -> 0f
                }.coerceIn(0f, 1f)
                emphases[slot] = emphasis
                val alpha = ((0.38f + 0.62f * emphasis) * 255f).roundToInt().coerceIn(88, 255)
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(alpha, 255, 255, 255)
                    textSize = baseSize
                    typeface = boldTypeface
                    setShadowLayer(4.5f, 0f, 1.5f, Color.argb((alpha * 0.55f).roundToInt(), 0, 0, 0))
                }
                val builder = StaticLayout.Builder.obtain(text, 0, text.length, tp, widthPx)
                    .setAlignment(if (isPlayerVariant) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(4f, 1.06f)
                    .setMaxLines(5)
                layouts.add(builder.build())
            }

            val activeSlotInVisible = visibleIndices.indexOf(idx).coerceAtLeast(0)
            val activeH = layouts.getOrNull(activeSlotInVisible)?.height?.toFloat() ?: 40f
            val prevH = if (activeSlotInVisible > 0) {
                layouts[activeSlotInVisible - 1].height.toFloat()
            } else {
                baseSize * 1.3f
            }
            val slideDist = (prevH + activeH) * 0.5f + lineGap
            val scrollShift = (1f - smoothT) * slideDist
            slotOffsets[activeSlotInVisible] = anchorCenterY - activeH * 0.5f + scrollShift
            for (k in activeSlotInVisible - 1 downTo 0) {
                slotOffsets[k] = slotOffsets[k + 1] - layouts[k].height - lineGap
            }
            for (k in activeSlotInVisible + 1 until layouts.size) {
                slotOffsets[k] = slotOffsets[k - 1] + layouts[k - 1].height + lineGap
            }

            val pivotXLocal = if (isPlayerVariant) widthPx * 0.5f else 0f
            for (k in layouts.indices) {
                val topY = slotOffsets[k]
                val h = layouts[k].height.toFloat()
                if (topY + h >= clipRect.top - 48f && topY <= clipRect.bottom + 48f) {
                    val s = 0.84f + 0.16f * emphases[k]
                    canvas.withTranslation(clipRect.left, topY) {
                        scale(s, s, pivotXLocal, h * 0.5f)
                        layouts[k].draw(this)
                    }
                }
            }
        }
    }

    private fun drawPlayerTransportFooter(
        canvas: Canvas,
        innerX: Float,
        rightX: Float,
        cardBottom: Float,
        currentPosMs: Long,
        totalDurationMs: Long,
        typeface: Typeface,
        isStory: Boolean,
    ) {
        val dur = totalDurationMs.coerceAtLeast(1_000L)
        val frac = (currentPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        val barY = cardBottom - if (isStory) 144f else 124f
        val barBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 255, 255, 255)
            strokeWidth = if (isStory) 7f else 6f
            strokeCap = Paint.Cap.ROUND
        }
        val barFg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(245, 255, 255, 255)
            strokeWidth = if (isStory) 7f else 6f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(innerX, barY, rightX, barY, barBg)
        val fillX = innerX + (rightX - innerX) * frac
        canvas.drawLine(innerX, barY, fillX, barY, barFg)
        canvas.drawCircle(fillX, barY, if (isStory) 8.5f else 7.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })

        val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 232, 236, 245)
            textSize = if (isStory) 22f else 19f
            this.typeface = typeface
        }
        val leftStr = formatClock(currentPosMs)
        val remStr = "-${formatClock((dur - currentPosMs).coerceAtLeast(0L))}"
        canvas.drawText(leftStr, innerX, barY + (if (isStory) 28f else 24f), timePaint)
        timePaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(remStr, rightX, barY + (if (isStory) 28f else 24f), timePaint)

        ShareCardRenderer.drawTransportGlyphs(
            canvas = canvas,
            centerX = (innerX + rightX) * 0.5f,
            centerY = cardBottom - (if (isStory) 80f else 68f),
            spacing = if (isStory) 122f else 104f,
            buttonScale = if (isStory) 1.24f else 1.08f,
        )

        ShareCardRenderer.drawVolumeBar(
            canvas = canvas,
            leftX = innerX,
            rightX = rightX,
            centerY = cardBottom - (if (isStory) 28f else 24f),
            fillFraction = 0.72f,
            barScale = if (isStory) 1.06f else 0.92f,
        )
    }

    private fun formatClock(ms: Long): String {
        val secs = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val m = secs / 60
        val s = secs % 60
        return "$m:${s.toString().padStart(2, '0')}"
    }

    private data class WavHeaderInfo(val dataOffset: Long, val dataBytes: Long)

    private fun parseWavHeader(file: File): WavHeaderInfo {
        if (!file.exists() || file.length() <= 44L) {
            error("Audio clip WAV file missing or empty")
        }
        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(12)
            raf.readFully(hdr)
            val riff = String(hdr, 0, 4, Charsets.US_ASCII)
            val wave = String(hdr, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") {
                return WavHeaderInfo(44L, (file.length() - 44L).coerceAtLeast(0L))
            }
            val chunkHdr = ByteArray(8)
            var pos = 12L
            while (pos + 8L <= file.length()) {
                raf.seek(pos)
                raf.readFully(chunkHdr)
                val id = String(chunkHdr, 0, 4, Charsets.US_ASCII)
                val sz = ByteBuffer.wrap(chunkHdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
                if (id == "data") {
                    val dataPos = pos + 8L
                    val avail = (file.length() - dataPos).coerceAtLeast(0L)
                    return WavHeaderInfo(dataPos, minOf(sz, avail))
                }
                pos += 8L + sz + (sz and 1L)
            }
            return WavHeaderInfo(44L, (file.length() - 44L).coerceAtLeast(0L))
        }
    }

    private fun isSoftwareVideoEncoder(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly) {
            return true
        }
        val lower = info.name.lowercase()
        return lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
    }

    private fun buildAvcFormat(width: Int, height: Int, bitrate: Int): MediaFormat =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
        }

    private fun createConfiguredAvcEncoder(
        width: Int,
        height: Int,
        targetBitrate: Int,
    ): MediaCodec {
        val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .codecInfos
            .asSequence()
            .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) } }
            .mapNotNull { info ->
                val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull()
                    ?: return@mapNotNull null
                if (!caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)) {
                    return@mapNotNull null
                }
                val videoCaps = caps.videoCapabilities
                val sizeSupported = videoCaps?.isSizeSupported(width, height) ?: true
                val isSoft = isSoftwareVideoEncoder(info)
                val tier = when {
                    !isSoft && sizeSupported -> 0
                    !isSoft -> 1
                    sizeSupported -> 2
                    else -> 3
                }
                val bitrate = videoCaps?.bitrateRange?.clamp(targetBitrate) ?: targetBitrate
                Triple(tier, info.name, bitrate)
            }
            .sortedBy { it.first }
            .toList()

        for ((_, name, bitrate) in candidates) {
            val codec = runCatching { MediaCodec.createByCodecName(name) }.getOrNull() ?: continue
            val fmt = buildAvcFormat(width, height, bitrate)
            if (runCatching { codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }.isSuccess) {
                return codec
            }
            runCatching { codec.release() }
        }

        val fallback = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        fallback.configure(buildAvcFormat(width, height, targetBitrate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        return fallback
    }

    private fun encodeVideoAndAudioToMp4(
        outFile: File,
        width: Int,
        height: Int,
        totalFrames: Int,
        audioWavFile: File,
        wavHeader: WavHeaderInfo,
        shouldCancel: () -> Boolean,
        drawFrameAtIndex: (Canvas, Int) -> Unit,
    ) {
        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, AUDIO_CHANNELS).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32_768)
        }

        var videoEncoder: MediaCodec? = null
        var audioEncoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var audioThread: Thread? = null

        var videoStarted = false
        var audioStarted = false
        var muxerStarted = false
        val muxerLock = Any()
        var videoTrackIdx = -1
        var audioTrackIdx = -1
        val bothTracksReady = CountDownLatch(2)
        val errorRef = AtomicReference<Throwable?>(null)

        var inputSurface: Surface? = null
        var eglSurfaceBlitter: EglSurfaceBitmapBlitter? = null

        fun isAborted(): Boolean = errorRef.get() != null || shouldCancel()

        fun onTrackFormatReady(isVideo: Boolean, format: MediaFormat) {
            val activeMuxer = muxer ?: return
            synchronized(muxerLock) {
                if (isVideo) {
                    if (videoTrackIdx < 0) {
                        videoTrackIdx = activeMuxer.addTrack(format)
                        bothTracksReady.countDown()
                    }
                } else {
                    if (audioTrackIdx < 0) {
                        audioTrackIdx = activeMuxer.addTrack(format)
                        bothTracksReady.countDown()
                    }
                }
                if (videoTrackIdx >= 0 && audioTrackIdx >= 0 && !muxerStarted) {
                    activeMuxer.start()
                    muxerStarted = true
                }
            }
        }

        fun drainOutput(
            codec: MediaCodec,
            isVideo: Boolean,
            bufferInfo: MediaCodec.BufferInfo,
            onEnd: () -> Unit,
        ) {
            while (!isAborted()) {
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        onTrackFormatReady(isVideo, codec.outputFormat)
                    }
                    outIdx >= 0 -> {
                        val encoded = codec.getOutputBuffer(outIdx)
                        val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (encoded != null && !isConfig && bufferInfo.size > 0) {
                            if (!muxerStarted) {
                                val ready = bothTracksReady.await(15, TimeUnit.SECONDS)
                                if (!ready && !muxerStarted) {
                                    errorRef.compareAndSet(
                                        null,
                                        IllegalStateException("Timed out waiting for encoder track formats"),
                                    )
                                }
                            }
                            synchronized(muxerLock) {
                                val activeMuxer = muxer
                                if (muxerStarted && activeMuxer != null) {
                                    val idx = if (isVideo) videoTrackIdx else audioTrackIdx
                                    encoded.position(bufferInfo.offset)
                                    encoded.limit(bufferInfo.offset + bufferInfo.size)
                                    activeMuxer.writeSampleData(idx, encoded, bufferInfo)
                                }
                            }
                        }
                        val eos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos) {
                            onEnd()
                            return
                        }
                    }
                }
            }
        }

        try {
            val vEnc = createConfiguredAvcEncoder(width, height, 6_000_000)
            videoEncoder = vEnc
            val aEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            audioEncoder = aEnc
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            inputSurface = vEnc.createInputSurface()
            eglSurfaceBlitter = EglSurfaceBitmapBlitter(inputSurface, width, height)
            vEnc.start()
            videoStarted = true

            aEnc.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aEnc.start()
            audioStarted = true

            val frameNs = 1_000_000_000L / VIDEO_FPS
            val worker = Thread {
                try {
                    val info = MediaCodec.BufferInfo()
                    val bytesPerSampleFrame = AUDIO_CHANNELS * 2
                    val maxFramesInClip = ((totalFrames.toLong() * SAMPLE_RATE) / VIDEO_FPS).coerceAtLeast(1)
                    val maxAudioBytes = minOf(wavHeader.dataBytes, maxFramesInClip * bytesPerSampleFrame)
                    var bytesReadTotal = 0L
                    var totalPcmFrames = 0L
                    var inputDone = false
                    var outputDone = false
                    val tempBuf = ByteArray(8192)

                    RandomAccessFile(audioWavFile, "r").use { raf ->
                        raf.seek(wavHeader.dataOffset)
                        while (!outputDone && !isAborted() && !Thread.currentThread().isInterrupted) {
                            if (!inputDone) {
                                val inIdx = aEnc.dequeueInputBuffer(10_000L)
                                if (inIdx >= 0) {
                                    val inBuf = aEnc.getInputBuffer(inIdx)
                                    val remaining = (maxAudioBytes - bytesReadTotal).coerceAtLeast(0L)
                                    if (inBuf == null || remaining <= 0L) {
                                        val ptsUs = (totalPcmFrames * 1_000_000L) / SAMPLE_RATE
                                        aEnc.queueInputBuffer(
                                            inIdx,
                                            0,
                                            0,
                                            ptsUs,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                        )
                                        inputDone = true
                                    } else {
                                        inBuf.clear()
                                        val rawToRead = minOf(inBuf.capacity(), tempBuf.size, remaining.toInt())
                                        val alignedToRead = (rawToRead / bytesPerSampleFrame) * bytesPerSampleFrame
                                        var totalRead = 0
                                        while (totalRead < alignedToRead) {
                                            val n = raf.read(tempBuf, totalRead, alignedToRead - totalRead)
                                            if (n <= 0) break
                                            totalRead += n
                                        }
                                        val usableBytes = (totalRead / bytesPerSampleFrame) * bytesPerSampleFrame
                                        if (usableBytes <= 0) {
                                            val ptsUs = (totalPcmFrames * 1_000_000L) / SAMPLE_RATE
                                            aEnc.queueInputBuffer(
                                                inIdx,
                                                0,
                                                0,
                                                ptsUs,
                                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                            )
                                            inputDone = true
                                        } else {
                                            inBuf.put(tempBuf, 0, usableBytes)
                                            val ptsUs = (totalPcmFrames * 1_000_000L) / SAMPLE_RATE
                                            aEnc.queueInputBuffer(inIdx, 0, usableBytes, ptsUs, 0)
                                            bytesReadTotal += usableBytes
                                            totalPcmFrames += (usableBytes / bytesPerSampleFrame)
                                        }
                                    }
                                }
                            }
                            drainOutput(aEnc, isVideo = false, info) { outputDone = true }
                        }
                    }
                } catch (t: Throwable) {
                    errorRef.compareAndSet(null, t)
                } finally {
                    if (audioTrackIdx < 0) {
                        errorRef.compareAndSet(
                            null,
                            IllegalStateException("Audio encoder finished without track format"),
                        )
                        bothTracksReady.countDown()
                    }
                }
            }.apply { name = "ferric-mp4-audio" }
            audioThread = worker
            worker.start()

            val videoInfo = MediaCodec.BufferInfo()
            val frameBmp = createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val frameCanvas = Canvas(frameBmp)
            try {
                for (f in 0 until totalFrames) {
                    if (isAborted()) break
                    drawFrameAtIndex(frameCanvas, f)
                    eglSurfaceBlitter.blitBitmap(frameBmp, f * frameNs)
                    drainOutput(vEnc, isVideo = true, videoInfo) {}
                }
                if (!isAborted()) {
                    vEnc.signalEndOfInputStream()
                    var videoDone = false
                    while (!videoDone && !isAborted()) {
                        drainOutput(vEnc, isVideo = true, videoInfo) { videoDone = true }
                    }
                }
            } finally {
                frameBmp.recycle()
            }

            if (shouldCancel()) {
                worker.interrupt()
                bothTracksReady.countDown()
                worker.join(3_000)
                runCatching { outFile.delete() }
                throw kotlinx.coroutines.CancellationException("Video export cancelled")
            }
            worker.join(15_000)
            if (worker.isAlive) {
                errorRef.compareAndSet(null, IllegalStateException("Audio encoder thread timed out"))
                worker.interrupt()
                bothTracksReady.countDown()
                worker.join(2_000)
            }
            errorRef.get()?.let { err ->
                runCatching { outFile.delete() }
                throw err
            }
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            throw t
        } finally {
            audioThread?.let { t ->
                if (t.isAlive) {
                    t.interrupt()
                    bothTracksReady.countDown()
                    runCatching { t.join(2_000) }
                }
            }
            runCatching { eglSurfaceBlitter?.release() }
            runCatching { inputSurface?.release() }
            if (videoStarted) runCatching { videoEncoder?.stop() }
            runCatching { videoEncoder?.release() }
            if (audioThread?.isAlive != true) {
                if (audioStarted) runCatching { audioEncoder?.stop() }
                runCatching { audioEncoder?.release() }
            }
            synchronized(muxerLock) {
                val activeMuxer = muxer
                muxer = null
                if (muxerStarted) {
                    runCatching { activeMuxer?.stop() }
                }
                runCatching { activeMuxer?.release() }
            }
        }
    }

    /**
     * Minimal OpenGL ES 2.0 offscreen blitter feeding hardware `MediaCodec` Surface frames
     * with exact nanosecond `eglPresentationTimeANDROID` timestamps.
     */
    private class EglSurfaceBitmapBlitter(
        surface: Surface,
        private val width: Int,
        private val height: Int,
    ) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var programId = 0
        private var textureId = 0
        private var texInitialized = false
        private val vertexBuf: FloatBuffer

        init {
            val vertices = floatArrayOf(
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f,
            )
            vertexBuf = ByteBuffer.allocateDirect(vertices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(vertices)
                    position(0)
                }

            try {
                eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                check(eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                    "eglGetDisplay failed (0x${EGL14.eglGetError().toString(16)})"
                }
                val version = IntArray(2)
                check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                    "eglInitialize failed (0x${EGL14.eglGetError().toString(16)})"
                }
                val cfg = chooseEglConfig(eglDisplay)

                val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
                eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
                check(eglContext !== EGL14.EGL_NO_CONTEXT) {
                    "eglCreateContext failed (0x${EGL14.eglGetError().toString(16)})"
                }
                val surfAttribs = intArrayOf(EGL14.EGL_NONE)
                eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, surface, surfAttribs, 0)
                check(eglSurface !== EGL14.EGL_NO_SURFACE) {
                    "eglCreateWindowSurface failed (0x${EGL14.eglGetError().toString(16)})"
                }
                check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                    "eglMakeCurrent failed (0x${EGL14.eglGetError().toString(16)})"
                }

                programId = createProgram()
                val tex = IntArray(1)
                GLES20.glGenTextures(1, tex, 0)
                textureId = tex[0]
                check(textureId != 0) { "glGenTextures returned 0" }
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            } catch (t: Throwable) {
                runCatching { release() }
                throw t
            }
        }

        private fun chooseEglConfig(display: EGLDisplay): EGLConfig {
            val withRecordable = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE,
            )
            val fallback = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE,
            )
            for (attribs in listOf(withRecordable, fallback)) {
                val configs = arrayOfNulls<EGLConfig>(1)
                val numConfigs = IntArray(1)
                if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) &&
                    numConfigs[0] > 0 && configs[0] != null
                ) {
                    return configs[0]!!
                }
            }
            error("Failed to select EGLConfig for MP4 encoder (0x${EGL14.eglGetError().toString(16)})")
        }

        fun blitBitmap(bitmap: Bitmap, ptsNs: Long) {
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                "eglMakeCurrent failed in blitBitmap (0x${EGL14.eglGetError().toString(16)})"
            }
            GLES20.glViewport(0, 0, width, height)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            if (!texInitialized) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                texInitialized = true
            } else {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            }

            GLES20.glUseProgram(programId)
            val posLoc = GLES20.glGetAttribLocation(programId, "aPos")
            val texLoc = GLES20.glGetAttribLocation(programId, "aTex")
            val sampLoc = GLES20.glGetUniformLocation(programId, "uTex")
            GLES20.glUniform1i(sampLoc, 0)

            vertexBuf.position(0)
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuf)

            vertexBuf.position(2)
            GLES20.glEnableVertexAttribArray(texLoc)
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
            check(EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                "eglSwapBuffers failed (0x${EGL14.eglGetError().toString(16)})"
            }
        }

        fun release() {
            // Never call eglTerminate(EGL_DEFAULT_DISPLAY): it is shared process-wide with HWUI / Compose RenderThread.
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                if (eglSurface !== EGL14.EGL_NO_SURFACE &&
                    eglContext !== EGL14.EGL_NO_CONTEXT &&
                    EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                ) {
                    if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                    if (programId != 0) GLES20.glDeleteProgram(programId)
                }
                textureId = 0
                programId = 0
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
                if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglReleaseThread()
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }

        private fun createProgram(): Int {
            val vs = compileShader(
                GLES20.GL_VERTEX_SHADER,
                """
                attribute vec2 aPos;
                attribute vec2 aTex;
                varying vec2 vTex;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vTex = aTex;
                }
                """.trimIndent(),
            )
            val fs = try {
                compileShader(
                    GLES20.GL_FRAGMENT_SHADER,
                    """
                    precision mediump float;
                    varying vec2 vTex;
                    uniform sampler2D uTex;
                    void main() {
                        gl_FragColor = texture2D(uTex, vTex);
                    }
                    """.trimIndent(),
                )
            } catch (t: Throwable) {
                GLES20.glDeleteShader(vs)
                throw t
            }
            val prog = GLES20.glCreateProgram()
            if (prog == 0) {
                GLES20.glDeleteShader(vs)
                GLES20.glDeleteShader(fs)
                error("glCreateProgram returned 0")
            }
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
            if (linkStatus[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(prog)
                GLES20.glDeleteProgram(prog)
                error("GLES program link failed: $log")
            }
            return prog
        }

        private fun compileShader(type: Int, src: String): Int {
            val id = GLES20.glCreateShader(type)
            check(id != 0) { "glCreateShader($type) returned 0" }
            GLES20.glShaderSource(id, src)
            GLES20.glCompileShader(id)
            val status = IntArray(1)
            GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(id)
                GLES20.glDeleteShader(id)
                error("GLES shader compile failed ($type): $log")
            }
            return id
        }
    }
}
