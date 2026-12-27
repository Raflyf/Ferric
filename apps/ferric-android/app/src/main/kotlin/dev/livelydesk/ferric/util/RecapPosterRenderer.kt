package dev.livelydesk.ferric.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import dev.livelydesk.ferric.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.ferric_mobile_ffi.FfiAnnualRecap
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Four cohesive dark studio colorways for 1080x1920 Year in Sound share posters
 * (all deep OLED-friendly atmospheres — zero harsh white flashbangs).
 */
enum class RecapPosterTheme(
    val id: String,
    val label: String,
    val bgTopArgb: Int,
    val bgBotArgb: Int,
    val orbAArgb: Int,
    val orbBArgb: Int,
    val panelArgb: Int,
    val inkArgb: Int,
    val mutedInkArgb: Int,
    val accentArgb: Int,
) {
    OBSIDIAN(
        id = "obsidian",
        label = "Obsidian",
        bgTopArgb = 0xFF08090F.toInt(),
        bgBotArgb = 0xFF101322.toInt(),
        orbAArgb = 0xFF4F46E5.toInt(),
        orbBArgb = 0xFFF59E0B.toInt(),
        panelArgb = 0x1AFFFFFF,
        inkArgb = 0xFFF8FAFC.toInt(),
        mutedInkArgb = 0xFF9CA3B8.toInt(),
        accentArgb = 0xFFFBBF24.toInt(),
    ),
    MIDNIGHT(
        id = "midnight",
        label = "Midnight",
        bgTopArgb = 0xFF060C1C.toInt(),
        bgBotArgb = 0xFF0D1B38.toInt(),
        orbAArgb = 0xFF0284C7.toInt(),
        orbBArgb = 0xFF6366F1.toInt(),
        panelArgb = 0x1AFFFFFF,
        inkArgb = 0xFFF8FAFC.toInt(),
        mutedInkArgb = 0xFF9EB4D6.toInt(),
        accentArgb = 0xFF38BDF8.toInt(),
    ),
    VELVET(
        id = "velvet",
        label = "Velvet",
        bgTopArgb = 0xFF13070D.toInt(),
        bgBotArgb = 0xFF220C19.toInt(),
        orbAArgb = 0xFFE11D48.toInt(),
        orbBArgb = 0xFF9333EA.toInt(),
        panelArgb = 0x1AFFFFFF,
        inkArgb = 0xFFFFF7F8.toInt(),
        mutedInkArgb = 0xFFD4A3B3.toInt(),
        accentArgb = 0xFFFB7185.toInt(),
    ),
    EMERALD(
        id = "emerald",
        label = "Emerald",
        bgTopArgb = 0xFF05110E.toInt(),
        bgBotArgb = 0xFF0A221B.toInt(),
        orbAArgb = 0xFF059669.toInt(),
        orbBArgb = 0xFF0D9488.toInt(),
        panelArgb = 0x1AFFFFFF,
        inkArgb = 0xFFF4FBF8.toInt(),
        mutedInkArgb = 0xFF96BFB1.toInt(),
        accentArgb = 0xFF34D399.toInt(),
    ),
}

/**
 * Generates a studio-grade 1080x1920 dark atmospheric PNG poster for Ferric Year in Sound
 * using real album artwork, smooth radial aurora depth, and clean Figtree + JetBrains Mono typography.
 */
object RecapPosterRenderer {
    private val MONTH_ABBR = listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")

    suspend fun shareRecapPoster(
        context: Context,
        recap: FfiAnnualRecap,
        theme: RecapPosterTheme = RecapPosterTheme.OBSIDIAN,
    ): Result<Unit> = runCatching {
        val heroArtUrl = recap.topTracks.firstOrNull()?.thumbnailUrl
            ?: recap.topAlbums.firstOrNull()?.thumbnailUrl
            ?: recap.topArtists.firstOrNull()?.thumbnailUrl
        val artBmp = if (!heroArtUrl.isNullOrBlank()) {
            ShareCardRenderer.fetchBitmap(context, heroArtUrl, maxSize = 640)
        } else {
            null
        }
        val file = try {
            withContext(Dispatchers.Default) {
                renderPosterToFile(context, recap, theme, artBmp)
            }
        } finally {
            artBmp?.let { runCatching { it.recycle() } }
        }
        ShareCardRenderer.launchShareFileIntent(
            context = context,
            file = file,
            mimeType = "image/png",
            chooserTitle = "Share ${recap.year} Year in Sound",
            shareText = "My ${recap.year} Ferric Year in Sound: ${
                String.format(Locale.US, "%,d", recap.totalMinutes.toLong())
            } minutes · #1 ${recap.topArtists.firstOrNull()?.artist ?: "Music"} · ${recap.personaName}.",
            clipLabel = "Ferric Year in Sound ${recap.year}",
        )
    }

    private fun renderPosterToFile(
        context: Context,
        recap: FfiAnnualRecap,
        theme: RecapPosterTheme,
        artBitmap: Bitmap?,
    ): File {
        val w = 1080
        val h = 1920
        val bmp = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            val displayBase = runCatching { ResourcesCompat.getFont(context, R.font.figtree) }.getOrNull()
                ?: Typeface.SANS_SERIF
            val bodyBase = runCatching { ResourcesCompat.getFont(context, R.font.dm_sans) }.getOrNull()
                ?: Typeface.SANS_SERIF
            val monoBase = runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull()
                ?: Typeface.MONOSPACE
            val displayHeavy = Typeface.create(displayBase, Typeface.BOLD)
            val bodyBold = Typeface.create(bodyBase, Typeface.BOLD)
            val monoBold = Typeface.create(monoBase, Typeface.BOLD)

            // 1. Deep velvet gradient base + luminous blurred aurora depth orbs
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w * 0.4f, h.toFloat(),
                    intArrayOf(theme.bgTopArgb, theme.bgBotArgb, theme.bgTopArgb),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

            // Soft blurred hero artwork wash in upper half (Apple Music Replay atmosphere)
            if (artBitmap != null && !artBitmap.isRecycled) {
                val washPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 42 }
                canvas.drawBitmap(
                    artBitmap,
                    Rect(0, 0, artBitmap.width, artBitmap.height),
                    RectF(-120f, -80f, w + 120f, h * 0.62f),
                    washPaint,
                )
                val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f, 0f, 0f, h * 0.68f,
                        intArrayOf(withAlpha(theme.bgTopArgb, 0xB8), withAlpha(theme.bgTopArgb, 0xF2), theme.bgTopArgb),
                        floatArrayOf(0f, 0.72f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawRect(0f, 0f, w.toFloat(), h * 0.68f, scrimPaint)
            }

            val orbAPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.82f, h * 0.18f, w * 0.72f,
                    intArrayOf(withAlpha(theme.orbAArgb, 0x5A), 0x00000000),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(w * 0.82f, h * 0.18f, w * 0.72f, orbAPaint)

            val orbBPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.18f, h * 0.78f, w * 0.68f,
                    intArrayOf(withAlpha(theme.orbBArgb, 0x40), 0x00000000),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(w * 0.18f, h * 0.78f, w * 0.68f, orbBPaint)

            val padX = 76f
            val contentW = w - padX * 2f

            // 2. Clean Editorial Masthead
            val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.accentArgb
                textSize = 28f
                typeface = monoBold
                letterSpacing = 0.14f
            }
            val yearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.mutedInkArgb
                textSize = 28f
                typeface = monoBold
                textAlign = Paint.Align.RIGHT
                letterSpacing = 0.08f
            }
            canvas.drawText("FERRIC · YEAR IN SOUND", padX, 118f, brandPaint)
            canvas.drawText("${recap.year}", w - padX, 118f, yearPaint)

            // 3. Hero Section: Crisp Album Art on Right, Massive Tabular Minutes on Left
            val artSize = 304f
            val artLeft = w - padX - artSize
            val artTop = 186f
            val artRect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize)
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
            canvas.drawRoundRect(
                RectF(artLeft + 6f, artTop + 14f, artLeft + artSize + 6f, artTop + artSize + 14f),
                32f, 32f, shadowPaint,
            )
            if (artBitmap != null && !artBitmap.isRecycled) {
                val clipPath = Path().apply { addRoundRect(artRect, 32f, 32f, Path.Direction.CW) }
                canvas.withClip(clipPath) {
                    val side = minOf(artBitmap.width, artBitmap.height)
                    val sx = (artBitmap.width - side) / 2
                    val sy = (artBitmap.height - side) / 2
                    drawBitmap(
                        artBitmap,
                        Rect(sx, sy, sx + side, sy + side),
                        artRect,
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
                    )
                }
            } else {
                val fallbackBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF }
                canvas.drawRoundRect(artRect, 32f, 32f, fallbackBg)
            }
            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = 0x38FFFFFF
            }
            canvas.drawRoundRect(artRect, 32f, 32f, rimPaint)

            val minutesStr = String.format(Locale.US, "%,d", recap.totalMinutes.toLong())
            val heroSize = when {
                minutesStr.length >= 7 -> 96f
                minutesStr.length >= 6 -> 114f
                else -> 136f
            }
            val heroPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.inkArgb
                textSize = heroSize
                typeface = displayHeavy
                letterSpacing = -0.04f
            }
            val heroSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.accentArgb
                textSize = 36f
                typeface = displayHeavy
            }
            val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.mutedInkArgb
                textSize = 29f
                typeface = bodyBold
            }
            canvas.drawText(minutesStr, padX - 4f, 304f, heroPaint)
            canvas.drawText("minutes listened", padX, 358f, heroSubPaint)
            val days = recap.totalDaysTenths.toFloat() / 10f
            canvas.drawText(
                String.format(Locale.US, "%.1f days · %,d plays", days, recap.totalPlays.toLong()),
                padX, 416f, metaPaint,
            )
            canvas.drawText(
                "${recap.uniqueTracks} songs · ${recap.uniqueArtists} artists",
                padX, 460f, metaPaint,
            )

            // 4. Frosted Glass Persona & Rhythm Strip
            val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.panelArgb }
            val panelBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = 0x24FFFFFF
            }
            val stripRect = RectF(padX, 552f, w - padX, 704f)
            canvas.drawRoundRect(stripRect, 32f, 32f, panelPaint)
            canvas.drawRoundRect(stripRect, 32f, 32f, panelBorder)

            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.accentArgb
                textSize = 22f
                typeface = monoBold
                letterSpacing = 0.12f
            }
            val cardTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.inkArgb
                textSize = 44f
                typeface = displayHeavy
                letterSpacing = -0.02f
            }
            val cardSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.mutedInkArgb
                textSize = 26f
                typeface = bodyBold
            }
            val rightLabel = Paint(labelPaint).apply { textAlign = Paint.Align.RIGHT }
            val rightTitle = Paint(cardTitle).apply { textAlign = Paint.Align.RIGHT; textSize = 36f }
            val rightSub = Paint(cardSub).apply { textAlign = Paint.Align.RIGHT }

            canvas.drawText("LISTENING PERSONA", padX + 36f, 602f, labelPaint)
            canvas.drawText(clip(recap.personaName, 18), padX + 36f, 658f, cardTitle)
            canvas.drawText(
                "Peak ${String.format(Locale.US, "%02d:00", recap.peakHour.toInt())} · ${recap.longestStreakDays}d streak",
                padX + 36f, 688f, cardSub,
            )

            canvas.drawText("TASTE PROFILE", w - padX - 36f, 602f, rightLabel)
            canvas.drawText(clip(recap.clubName, 18), w - padX - 36f, 654f, rightTitle)
            canvas.drawText("Replay ${recap.replayPct}% · New ${recap.discoveryPct}%", w - padX - 36f, 688f, rightSub)

            // 5. Top Songs & Top Artists Frosted Columns
            val colTop = 768f
            val colGap = 40f
            val colW = (contentW - colGap) * 0.5f
            val col1X = padX
            val col2X = padX + colW + colGap

            val rankPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.accentArgb
                textSize = 32f
                typeface = monoBold
            }
            val itemTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.inkArgb
                textSize = 32f
                typeface = bodyBold
            }
            val itemSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.mutedInkArgb
                textSize = 24f
                typeface = bodyBase
            }
            val hairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF; strokeWidth = 2f }

            canvas.drawText("TOP SONGS", col1X, colTop, labelPaint)
            canvas.drawText("TOP ARTISTS", col2X, colTop, labelPaint)
            canvas.drawLine(col1X, colTop + 20f, col1X + colW, colTop + 20f, hairPaint)
            canvas.drawLine(col2X, colTop + 20f, col2X + colW, colTop + 20f, hairPaint)

            var ySong = colTop + 78f
            recap.topTracks.take(5).forEachIndexed { idx, track ->
                canvas.drawText("0${idx + 1}", col1X, ySong, rankPaint)
                canvas.drawText(clip(track.title, 18), col1X + 60f, ySong, itemTitle)
                canvas.drawText("${clip(track.artist, 18)} · ${track.plays}x", col1X + 60f, ySong + 32f, itemSub)
                ySong += 98f
            }

            var yArtist = colTop + 78f
            recap.topArtists.take(5).forEachIndexed { idx, artist ->
                canvas.drawText("0${idx + 1}", col2X, yArtist, rankPaint)
                canvas.drawText(clip(artist.artist, 17), col2X + 60f, yArtist, itemTitle)
                canvas.drawText(
                    "${artist.plays} plays · ${artist.listenedMs.toLong() / 60_000L}m",
                    col2X + 60f, yArtist + 32f, itemSub,
                )
                yArtist += 98f
            }

            // 6. 12-Month Listening Pulse Card
            val pulseTop = 1334f
            canvas.drawText("MONTHLY RHYTHM", padX, pulseTop, labelPaint)
            val peakMonthIdx = (recap.peakMonth.toInt() - 1).coerceIn(0, 11)
            val monthNames = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
            canvas.drawText(
                "Peak ${monthNames[peakMonthIdx]} · ${recap.monthlyMinutes.getOrNull(peakMonthIdx) ?: 0} min",
                w - padX, pulseTop, rightSub,
            )

            val chartRect = RectF(padX, pulseTop + 26f, w - padX, pulseTop + 286f)
            canvas.drawRoundRect(chartRect, 30f, 30f, panelPaint)
            canvas.drawRoundRect(chartRect, 30f, 30f, panelBorder)

            val innerPadX = 36f
            val innerW = contentW - innerPadX * 2f
            val step = innerW / 12f
            val barW = step * 0.52f
            val maxBarH = 156f
            val baseLineY = chartRect.bottom - 52f
            val maxMin = recap.monthlyMinutes.maxOfOrNull { it.toLong() }?.coerceAtLeast(1L) ?: 1L
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 22f
                typeface = monoBold
                textAlign = Paint.Align.CENTER
            }
            recap.monthlyMinutes.take(12).forEachIndexed { idx, mins ->
                val frac = (mins.toFloat() / maxMin.toFloat()).coerceIn(0.06f, 1f)
                val bh = maxBarH * frac
                val bx = padX + innerPadX + idx * step + (step - barW) * 0.5f
                barPaint.color = when {
                    idx == peakMonthIdx -> theme.accentArgb
                    mins.toLong() > 0L -> withAlpha(theme.inkArgb, 0x8A)
                    else -> withAlpha(theme.inkArgb, 0x1E)
                }
                canvas.drawRoundRect(RectF(bx, baseLineY - bh, bx + barW, baseLineY), 10f, 10f, barPaint)
                axisPaint.color = if (idx == peakMonthIdx) theme.accentArgb else theme.mutedInkArgb
                canvas.drawText(MONTH_ABBR[idx], bx + barW * 0.5f, baseLineY + 34f, axisPaint)
            }

            // 7. Minimalist Studio Footer
            val footerY = 1776f
            val footerBrand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.inkArgb
                textSize = 44f
                typeface = displayHeavy
                letterSpacing = -0.02f
            }
            val footerNote = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.mutedInkArgb
                textSize = 24f
                typeface = monoBold
            }
            canvas.drawText("Ferric", padX, footerY, footerBrand)
            canvas.drawText(
                "${recap.activeDays} ACTIVE DAYS · ${recap.year} YEAR IN SOUND",
                padX, footerY + 42f, footerNote,
            )

            val outDir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
            val outFile = File(outDir, "ferric_recap_${recap.year}_${theme.id}.png")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 96, fos)
            }
            return outFile
        } finally {
            bmp.recycle()
        }
    }

    private fun withAlpha(argb: Int, alphaByte: Int): Int =
        (argb and 0x00FFFFFF) or ((alphaByte and 0xFF) shl 24)

    private fun clip(text: String, maxChars: Int): String {
        val clean = text.trim()
        return if (clean.length <= maxChars) clean else clean.take((maxChars - 1).coerceAtLeast(1)) + "…"
    }
}
