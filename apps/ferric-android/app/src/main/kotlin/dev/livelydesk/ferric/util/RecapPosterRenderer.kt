package dev.livelydesk.ferric.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.ferric_mobile_ffi.FfiAnnualRecap
import java.io.File
import java.io.FileOutputStream

/**
 * Generates a crisp 1080x1920 editorial PNG poster for Ferric Year in Sound and shares it
 * via the existing FileProvider `shared_cards/` path.
 */
object RecapPosterRenderer {
    suspend fun shareRecapPoster(
        context: Context,
        recap: FfiAnnualRecap,
        accentArgb: Int,
    ): Result<Unit> = runCatching {
        val file = withContext(Dispatchers.Default) {
            renderPosterToFile(context, recap, accentArgb)
        }
        ShareCardRenderer.launchShareFileIntent(
            context = context,
            file = file,
            mimeType = "image/png",
            chooserTitle = "Share ${recap.year} Year in Sound",
            shareText = "My ${recap.year} Ferric Year in Sound: ${recap.totalMinutes} minutes across ${recap.totalPlays} plays.",
            clipLabel = "Ferric Year in Sound ${recap.year}",
        )
    }

    private fun renderPosterToFile(
        context: Context,
        recap: FfiAnnualRecap,
        accentArgb: Int,
    ): File {
        val w = 1080
        val h = 1920
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(0xFF070B2A.toInt(), 0xFF131D58.toInt(), blendDark(accentArgb, 0.34f)),
                    floatArrayOf(0f, 0.54f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

            // Concentric editorial vinyl rings in upper-right corner
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
                color = (accentArgb and 0x00FFFFFF) or (0x36 shl 24)
            }
            for (r in 1..6) {
                canvas.drawCircle(w * 0.90f, h * 0.14f, 110f + r * 72f, ringPaint)
            }
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = (accentArgb and 0x00FFFFFF) or (0x34 shl 24)
            }
            canvas.drawCircle(w * 0.85f, h * 0.14f, 340f, glowPaint)
            val borderFrame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 4f
                color = (accentArgb and 0x00FFFFFF) or (0x44 shl 24)
            }
            canvas.drawRoundRect(RectF(28f, 28f, w - 28f, h - 28f), 44f, 44f, borderFrame)

            val kicker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentArgb
                textSize = 32f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                letterSpacing = 0.16f
            }
            val hero = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFF4F4F7.toInt()
                textSize = 112f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFB8BCCB.toInt()
                textSize = 38f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val section = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF8F95A8.toInt()
                textSize = 26f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                letterSpacing = 0.12f
            }
            val rowTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFF4F4F7.toInt()
                textSize = 36f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val rowMeta = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF9EA4B8.toInt()
                textSize = 28f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val rowMetaRight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF9EA4B8.toInt()
                textSize = 26f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                textAlign = Paint.Align.RIGHT
            }
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x1EFFFFFF
            }
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentArgb
            }

            canvas.drawText("FERRIC · YEAR IN SOUND ${recap.year}", 80f, 130f, kicker)
            canvas.drawText("${recap.totalMinutes}", 74f, 266f, hero)
            val days = recap.totalDaysTenths.toFloat() / 10f
            canvas.drawText(
                String.format(java.util.Locale.US, "minutes listened  ·  %.1f days  ·  %d plays", days, recap.totalPlays.toLong()),
                80f,
                328f,
                sub,
            )

            // Persona / Club highlight strip
            canvas.drawRoundRect(RectF(80f, 384f, w - 80f, 504f), 28f, 28f, cardPaint)
            canvas.drawText("LISTENING PERSONA", 116f, 430f, section)
            canvas.drawText(clip(recap.personaName, 24), 116f, 478f, rowTitle)
            canvas.drawText(clip(recap.clubName, 24), w - 116f, 478f, rowMetaRight)

            // Top Songs
            var y = 582f
            canvas.drawText("TOP SONGS", 80f, y, section)
            y += 48f
            recap.topTracks.take(5).forEachIndexed { idx, track ->
                canvas.drawText("${idx + 1}.  ${clip(track.title, 28)}", 80f, y, rowTitle)
                canvas.drawText("${clip(track.artist, 28)}  ·  ${track.plays} plays", 132f, y + 32f, rowMeta)
                y += 84f
            }

            // Top Artists
            y += 28f
            canvas.drawText("TOP ARTISTS", 80f, y, section)
            y += 46f
            recap.topArtists.take(5).forEachIndexed { idx, artist ->
                canvas.drawText("${idx + 1}.  ${clip(artist.artist, 22)}", 80f, y, rowTitle)
                canvas.drawText("${artist.plays} plays  ·  ${artist.listenedMs.toLong() / 60_000L} min", w - 80f, y, rowMetaRight)
                y += 58f
            }

            // Mini Monthly Pulse Bar Chart (clears footer cleanly with >=120px margin)
            y += 34f
            canvas.drawText("MONTHLY PULSE", 80f, y, section)
            y += 24f
            val chartTop = y
            val chartH = 116f
            val maxMonth = recap.monthlyMinutes.maxOfOrNull { it.toLong() }?.coerceAtLeast(1L) ?: 1L
            val barW = ((w - 160f) / 12f) * 0.68f
            val step = (w - 160f) / 12f
            recap.monthlyMinutes.take(12).forEachIndexed { idx, mins ->
                val frac = (mins.toFloat() / maxMonth.toFloat()).coerceIn(0.06f, 1f)
                val left = 80f + idx * step
                val bh = chartH * frac
                canvas.drawRoundRect(
                    RectF(left, chartTop + chartH - bh, left + barW, chartTop + chartH),
                    8f, 8f, barPaint,
                )
            }

            // Footer summary
            canvas.drawText(
                "Replay ${recap.replayPct}% · Discovery ${recap.discoveryPct}% · Longest streak ${recap.longestStreakDays} days",
                80f, h - 118f, rowMeta,
            )
            canvas.drawText("Built locally with Ferric Hi-Fi Player", 80f, h - 68f, kicker)

            val outDir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
            val outFile = File(outDir, "ferric_recap_${recap.year}.png")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 95, fos)
            }
            return outFile
        } finally {
            bmp.recycle()
        }
    }

    private fun clip(text: String, maxChars: Int): String {
        val clean = text.trim()
        return if (clean.length <= maxChars) clean else clean.take((maxChars - 1).coerceAtLeast(1)) + "…"
    }

    private fun blendDark(argb: Int, amount: Float): Int {
        val r = (((argb ushr 16) and 0xFF) * amount).toInt().coerceIn(0, 255)
        val g = (((argb ushr 8) and 0xFF) * amount).toInt().coerceIn(0, 255)
        val b = ((argb and 0xFF) * amount).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
