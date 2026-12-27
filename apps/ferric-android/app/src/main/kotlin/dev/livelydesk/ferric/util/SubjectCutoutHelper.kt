package dev.livelydesk.ferric.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

enum class SubjectCutoutEffect(val label: String) {
    NONE("Clean"),
    THIN_LINE("Hairline"),
    NEON_GLOW("Rim Glow"),
    STICKER_BORDER("Sticker"),
    CHROMATIC_OFFSET("Chroma"),
    DOUBLE_OUTLINE("Double"),
}

/**
 * Extracts a crisp foreground cutout bitmap (people, pets, products, instruments, objects)
 * using ML Kit Subject Segmentation with automatic bundled Selfie Segmentation fallback so
 * Poster cards can layer naturally behind foreground subjects.
 */
object SubjectCutoutHelper {
    private data class MaskGrid(
        val width: Int,
        val height: Int,
        val alpha: FloatArray,
    )

    suspend fun extractSubjectCutout(
        context: Context,
        croppedBackdrop: Bitmap,
        darkenFraction: Float = 0f,
    ): Bitmap? = withContext(Dispatchers.Default) {
        try {
            extractSubjectCutoutUnsafe(context, croppedBackdrop, darkenFraction)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun extractSubjectCutoutUnsafe(
        context: Context,
        croppedBackdrop: Bitmap,
        darkenFraction: Float,
    ): Bitmap? = withContext(Dispatchers.Default) {
        if (croppedBackdrop.isRecycled) return@withContext null
        val srcW = croppedBackdrop.width.coerceAtLeast(1)
        val srcH = croppedBackdrop.height.coerceAtLeast(1)
        val maxSegDim = 768
        val scale = if (maxOf(srcW, srcH) > maxSegDim) {
            maxSegDim.toFloat() / maxOf(srcW, srcH).toFloat()
        } else {
            1f
        }
        val workW = (srcW * scale).roundToInt().coerceAtLeast(64)
        val workH = (srcH * scale).roundToInt().coerceAtLeast(64)
        val workBmp = if (workW != srcW || workH != srcH) {
            Bitmap.createScaledBitmap(croppedBackdrop, workW, workH, true)
        } else {
            croppedBackdrop
        }

        try {
            val grid = trySubjectSegmentation(context, workBmp)
                ?: trySelfieSegmentation(workBmp)
                ?: return@withContext null

            val refinedMask = refineMaskGrid(grid.width, grid.height, grid.alpha)
            val fgCount = refinedMask.count { it >= 0.54f }
            val fgRatio = fgCount.toFloat() / refinedMask.size.coerceAtLeast(1).toFloat()
            if (fgRatio < 0.015f || fgRatio > 0.96f) {
                return@withContext null
            }

            // Build cutout on target source resolution with morphological mask refinement,
            // tighter smoothstep confidence ramp, and gentle boundary color decontamination.
            val outBmp = createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
            val srcPixels = IntArray(srcW * srcH)
            croppedBackdrop.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
            val mw = grid.width
            val mh = grid.height
            val dimScale = (1f - darkenFraction.coerceIn(0f, 0.85f) * 0.40f).coerceIn(0.45f, 1f)

            for (y in 0 until srcH) {
                val fy = if (srcH <= 1) 0f else (y.toFloat() / (srcH - 1).toFloat()) * (mh - 1).toFloat()
                val y0 = fy.toInt().coerceIn(0, mh - 1)
                val y1 = (y0 + 1).coerceIn(0, mh - 1)
                val wy = fy - y0
                val rowOff = y * srcW
                val mRow0 = y0 * mw
                val mRow1 = y1 * mw
                for (x in 0 until srcW) {
                    val fx = if (srcW <= 1) 0f else (x.toFloat() / (srcW - 1).toFloat()) * (mw - 1).toFloat()
                    val x0 = fx.toInt().coerceIn(0, mw - 1)
                    val x1 = (x0 + 1).coerceIn(0, mw - 1)
                    val wx = fx - x0

                    val a00 = refinedMask[mRow0 + x0]
                    val a10 = refinedMask[mRow0 + x1]
                    val a01 = refinedMask[mRow1 + x0]
                    val a11 = refinedMask[mRow1 + x1]
                    val rawConf = (a00 * (1f - wx) + a10 * wx) * (1f - wy) +
                        (a01 * (1f - wx) + a11 * wx) * wy

                    val alphaNorm = smoothstep(0.54f, 0.86f, rawConf)
                    if (alphaNorm <= 0.01f) {
                        srcPixels[rowOff + x] = Color.TRANSPARENT
                    } else {
                        val px = srcPixels[rowOff + x]
                        val aOut = (alphaNorm * 255f).roundToInt().coerceIn(0, 255)
                        val edgeDespill = 0.88f + 0.12f * smoothstep(0.54f, 0.94f, rawConf)
                        val effDim = dimScale * edgeDespill
                        val rOut = (((px ushr 16) and 0xFF) * effDim).roundToInt().coerceIn(0, 255)
                        val gOut = (((px ushr 8) and 0xFF) * effDim).roundToInt().coerceIn(0, 255)
                        val bOut = ((px and 0xFF) * effDim).roundToInt().coerceIn(0, 255)
                        srcPixels[rowOff + x] = (aOut shl 24) or (rOut shl 16) or (gOut shl 8) or bOut
                    }
                }
            }
            outBmp.setPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
            outBmp
        } finally {
            if (workBmp !== croppedBackdrop) {
                workBmp.recycle()
            }
        }
    }

    /** Center-crops [src] cleanly to exact `[targetW x targetH]` proportions before segmentation. */
    fun cropCenterToTarget(
        src: Bitmap,
        targetW: Int,
        targetH: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        bgScale: Float = 1f,
    ): Bitmap {
        val out = createBitmap(targetW.coerceAtLeast(1), targetH.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = maxOf(
            targetW.toFloat() / src.width.coerceAtLeast(1).toFloat(),
            targetH.toFloat() / src.height.coerceAtLeast(1).toFloat(),
        )
        val dw = src.width * scale
        val dh = src.height * scale
        val dx = (targetW - dw) * 0.5f
        val dy = (targetH - dh) * 0.5f
        val effScale = bgScale.coerceIn(1f, 2.8f)
        val maxOx = (((dw * effScale) - targetW) * 0.5f / targetW.toFloat().coerceAtLeast(1f)).coerceAtLeast(0f)
        val maxOy = (((dh * effScale) - targetH) * 0.5f / targetH.toFloat().coerceAtLeast(1f)).coerceAtLeast(0f)
        val clampedOx = offsetX.coerceIn(-maxOx, maxOx)
        val clampedOy = offsetY.coerceIn(-maxOy, maxOy)
        canvas.save()
        canvas.translate(clampedOx * targetW, clampedOy * targetH)
        canvas.scale(effScale, effScale, targetW * 0.5f, targetH * 0.5f)
        canvas.drawBitmap(
            src,
            null,
            RectF(dx, dy, dx + dw, dy + dh),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
        canvas.restore()
        return out
    }

    private suspend fun trySubjectSegmentation(context: Context, bmp: Bitmap): MaskGrid? {
        var segmenter: com.google.mlkit.vision.segmentation.subject.SubjectSegmenter? = null
        var mlBmp: Bitmap? = null
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        var deferredCloseOnComplete = false
        val releaseNow = {
            if (closed.compareAndSet(false, true)) {
                runCatching { segmenter?.close() }
                runCatching { mlBmp?.recycle() }
            }
        }
        return try {
            val subjectResultOpts = SubjectSegmenterOptions.SubjectResultOptions.Builder()
                .enableConfidenceMask()
                .build()
            val options = SubjectSegmenterOptions.Builder()
                .enableForegroundConfidenceMask()
                .enableMultipleSubjects(subjectResultOpts)
                .build()
            val client = SubjectSegmentation.getClient(options)
            segmenter = client
            // Private bitmap copy ensures caller cancellation/recycling never races with ML Kit's worker.
            val copy = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            mlBmp = copy
            val input = InputImage.fromBitmap(copy, 0)
            val task = client.process(input)
            val result = try {
                task.awaitTask()
            } catch (e: kotlinx.coroutines.CancellationException) {
                deferredCloseOnComplete = true
                task.addOnCompleteListener { releaseNow() }
                throw e
            }
            val w = bmp.width
            val h = bmp.height
            val count = w * h

            // Prefer multi-subject segmentation so disconnected background clutter is excluded
            // by spatial centrality and relative subject area before building the composite mask.
            val subjectGrid = buildMultiSubjectMask(result.subjects, w, h)
            if (subjectGrid != null) {
                return subjectGrid
            }

            val maskBuf = result.foregroundConfidenceMask ?: return null
            maskBuf.rewind()
            val alpha = FloatArray(count)
            val limit = minOf(count, maskBuf.remaining())
            for (i in 0 until limit) {
                alpha[i] = maskBuf.get().coerceIn(0f, 1f)
            }
            MaskGrid(w, h, alpha)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            val failed = segmenter
            if (failed != null) {
                runCatching {
                    ModuleInstall.getClient(context).installModules(
                        ModuleInstallRequest.newBuilder().addApi(failed).build(),
                    )
                }
            }
            null
        } finally {
            if (!deferredCloseOnComplete) {
                releaseNow()
            }
        }
    }

    private fun buildMultiSubjectMask(
        subjects: List<com.google.mlkit.vision.segmentation.subject.Subject>,
        w: Int,
        h: Int,
    ): MaskGrid? {
        if (subjects.isEmpty() || w <= 0 || h <= 0) return null
        data class ScoredSubject(
            val subject: com.google.mlkit.vision.segmentation.subject.Subject,
            val area: Int,
            val centerNormDist: Float,
            val score: Float,
        )

        val halfW = (w * 0.5f).coerceAtLeast(1f)
        val halfH = (h * 0.5f).coerceAtLeast(1f)
        val scored = subjects.mapNotNull { subject ->
            val buf = subject.confidenceMask ?: return@mapNotNull null
            val sw = subject.width
            val sh = subject.height
            if (sw <= 0 || sh <= 0) return@mapNotNull null
            buf.rewind()
            val total = minOf(sw * sh, buf.remaining())
            var area = 0
            for (i in 0 until total) {
                if (buf.get() >= 0.45f) area++
            }
            if (area <= 0) return@mapNotNull null
            val cx = subject.startX + sw * 0.5f
            val cy = subject.startY + sh * 0.5f
            val normDist = hypot((cx - halfW) / halfW, (cy - halfH) / halfH).coerceIn(0f, 1.4f)
            val score = area.toFloat() * (1f - 0.35f * normDist)
            ScoredSubject(subject, area, normDist, score)
        }
        if (scored.isEmpty()) return null

        val primary = scored.maxBy { it.score }
        val minSecondaryArea = (primary.area * 0.22f).roundToInt().coerceAtLeast(1)
        val selected = scored.filter { cand ->
            cand === primary || (cand.area >= minSecondaryArea && cand.centerNormDist <= 0.90f)
        }

        val combined = FloatArray(w * h)
        var anyWritten = false
        for (item in selected) {
            val s = item.subject
            val buf = s.confidenceMask ?: continue
            buf.rewind()
            val sw = s.width
            val sh = s.height
            val sx0 = s.startX
            val sy0 = s.startY
            val limit = minOf(sw * sh, buf.remaining())
            for (i in 0 until limit) {
                val lx = i % sw
                val ly = i / sw
                val gx = sx0 + lx
                val gy = sy0 + ly
                val conf = buf.get().coerceIn(0f, 1f)
                if (gx in 0 until w && gy in 0 until h) {
                    val idx = gy * w + gx
                    if (conf > combined[idx]) combined[idx] = conf
                    anyWritten = true
                }
            }
        }
        return if (anyWritten) MaskGrid(w, h, combined) else null
    }

    /**
     * Styles a foreground subject cutout bitmap cleanly with pure pixel distance-field / Canvas
     * passes (avoiding BlurMaskFilter & setShadowLayer so hardware Canvas previews match PNG exports).
     */
    fun applyCutoutEffect(
        cutoutBmp: Bitmap,
        effect: SubjectCutoutEffect,
        accentArgb: Int,
    ): Bitmap {
        if (effect == SubjectCutoutEffect.NONE || cutoutBmp.isRecycled) return cutoutBmp
        val w = cutoutBmp.width.coerceAtLeast(1)
        val h = cutoutBmp.height.coerceAtLeast(1)
        val pxScale = (minOf(w, h) / 1080f).coerceIn(0.45f, 1.45f)
        val outBmp = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outBmp)
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        if (effect == SubjectCutoutEffect.CHROMATIC_OFFSET) {
            val dx = 11f * pxScale
            val dy = 3.5f * pxScale
            val cyanPaint = Paint(bmpPaint).apply {
                alpha = 175
                colorFilter = PorterDuffColorFilter(Color.rgb(0, 229, 255), PorterDuff.Mode.SRC_IN)
            }
            val magentaPaint = Paint(bmpPaint).apply {
                alpha = 175
                colorFilter = PorterDuffColorFilter(Color.rgb(255, 48, 146), PorterDuff.Mode.SRC_IN)
            }
            canvas.drawBitmap(cutoutBmp, -dx, -dy, cyanPaint)
            canvas.drawBitmap(cutoutBmp, dx, dy, magentaPaint)
            canvas.drawBitmap(cutoutBmp, 0f, 0f, bmpPaint)
            return outBmp
        }

        // Cap peak working buffers on 32-bit / <=256MB-heap devices to stay safely under OOM while
        // still drawing the full-resolution subject bitmap crisply on top.
        val maxWorkDim = if (Runtime.getRuntime().maxMemory() <= 256L * 1024L * 1024L) 640 else 1080
        val downscale = maxOf(w, h) > maxWorkDim
        val workScaleRatio = if (downscale) maxWorkDim.toFloat() / maxOf(w, h).toFloat() else 1f
        val ew = (w * workScaleRatio).roundToInt().coerceAtLeast(1)
        val eh = (h * workScaleRatio).roundToInt().coerceAtLeast(1)
        val workPxScale = (minOf(ew, eh) / 1080f).coerceIn(0.32f, 1.45f)

        var workBmp: Bitmap? = null
        var underlayBmp: Bitmap? = null
        try {
            val sourceForPixels = if (downscale) {
                createBitmap(ew, eh, Bitmap.Config.ARGB_8888).also { scaled ->
                    workBmp = scaled
                    Canvas(scaled).drawBitmap(
                        cutoutBmp,
                        null,
                        RectF(0f, 0f, ew.toFloat(), eh.toFloat()),
                        bmpPaint,
                    )
                }
            } else {
                cutoutBmp
            }

            val count = ew * eh
            val pixels = IntArray(count)
            sourceForPixels.getPixels(pixels, 0, ew, 0, 0, ew, eh)
            val alphaBytes = ByteArray(count) { i -> ((pixels[i] ushr 24) and 0xFF).toByte() }
            val maxRadius = when (effect) {
                SubjectCutoutEffect.THIN_LINE -> 6f * workPxScale
                SubjectCutoutEffect.NEON_GLOW -> 28f * workPxScale
                SubjectCutoutEffect.STICKER_BORDER -> 20f * workPxScale
                SubjectCutoutEffect.DOUBLE_OUTLINE -> 15f * workPxScale
                SubjectCutoutEffect.NONE, SubjectCutoutEffect.CHROMATIC_OFFSET -> 14f * workPxScale
            }
            val dist = computeOutsideDistanceField(alphaBytes, ew, eh, maxRadius)
            // Reuse `pixels` in-place for the underlay to avoid allocating a second IntArray(count).
            pixels.fill(0)

            val brightAccent = lightenRgb(accentArgb, 0.30f)
            val hotCoreAccent = lightenRgb(accentArgb, 0.62f)
            val accR = (brightAccent ushr 16) and 0xFF
            val accG = (brightAccent ushr 8) and 0xFF
            val accB = brightAccent and 0xFF
            val hotR = (hotCoreAccent ushr 16) and 0xFF
            val hotG = (hotCoreAccent ushr 8) and 0xFF
            val hotB = hotCoreAccent and 0xFF

            when (effect) {
                SubjectCutoutEffect.THIN_LINE -> {
                    val outer = 3.2f * workPxScale
                    val aa = 1.4f * workPxScale
                    for (i in 0 until count) {
                        val d = dist[i]
                        if (d <= outer + aa) {
                            val t = if (d <= outer) 1f else 1f - smoothstep(outer, outer + aa, d)
                            val a = (t * 244f).roundToInt().coerceIn(0, 255)
                            if (a > 0) pixels[i] = (a shl 24) or 0xFFFFFF
                        }
                    }
                }
                SubjectCutoutEffect.NEON_GLOW -> {
                    val coreR = 2.4f * workPxScale
                    val decay = (7.6f * workPxScale).coerceAtLeast(1f)
                    val cutoff = 26f * workPxScale
                    for (i in 0 until count) {
                        val d = dist[i]
                        if (d <= cutoff) {
                            val edgeTaper = 1f - smoothstep(cutoff * 0.72f, cutoff, d)
                            val glow = exp(-d / decay) * edgeTaper
                            val coreMix = if (d <= coreR) 1f - (d / coreR) else 0f
                            val r = (accR * (1f - coreMix) + hotR * coreMix).roundToInt().coerceIn(0, 255)
                            val g = (accG * (1f - coreMix) + hotG * coreMix).roundToInt().coerceIn(0, 255)
                            val b = (accB * (1f - coreMix) + hotB * coreMix).roundToInt().coerceIn(0, 255)
                            val a = ((glow * 0.90f + coreMix * 0.25f) * 255f).roundToInt().coerceIn(0, 255)
                            if (a > 0) pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    }
                }
                SubjectCutoutEffect.STICKER_BORDER -> {
                    val solidR = 11.2f * workPxScale
                    val aa = 1.6f * workPxScale
                    val shadowEnd = 19.5f * workPxScale
                    for (i in 0 until count) {
                        val d = dist[i]
                        if (d <= solidR) {
                            pixels[i] = Color.rgb(250, 250, 252)
                        } else if (d <= solidR + aa) {
                            val whiteCov = 1f - smoothstep(solidR, solidR + aa, d)
                            val shadowCov = 0.30f * (1f - whiteCov)
                            val outA = ((whiteCov + shadowCov * (1f - whiteCov)) * 255f).roundToInt().coerceIn(0, 255)
                            val gray = if (outA > 0) ((whiteCov * 251f / (whiteCov + shadowCov * (1f - whiteCov))).roundToInt().coerceIn(0, 255)) else 0
                            pixels[i] = (outA shl 24) or (gray shl 16) or (gray shl 8) or gray
                        } else if (d <= shadowEnd) {
                            val shadowAlpha = ((1f - smoothstep(solidR + aa, shadowEnd, d)) * 78f).roundToInt().coerceIn(0, 255)
                            if (shadowAlpha > 0) pixels[i] = shadowAlpha shl 24
                        }
                    }
                }
                SubjectCutoutEffect.DOUBLE_OUTLINE -> {
                    val innerEnd = 3.8f * workPxScale
                    val innerFade = 5.0f * workPxScale
                    val outerStart = 8.4f * workPxScale
                    val outerMidA = 9.5f * workPxScale
                    val outerMidB = 12.2f * workPxScale
                    val outerEnd = 13.5f * workPxScale
                    for (i in 0 until count) {
                        val d = dist[i]
                        if (d <= innerFade) {
                            val t = if (d <= innerEnd) 1f else 1f - smoothstep(innerEnd, innerFade, d)
                            val a = (t * 238f).roundToInt().coerceIn(0, 255)
                            if (a > 0) pixels[i] = (a shl 24) or (accR shl 16) or (accG shl 8) or accB
                        } else if (d in outerStart..outerEnd) {
                            val t = when {
                                d < outerMidA -> smoothstep(outerStart, outerMidA, d)
                                d <= outerMidB -> 1f
                                else -> 1f - smoothstep(outerMidB, outerEnd, d)
                            }
                            val a = (t * 232f).roundToInt().coerceIn(0, 255)
                            if (a > 0) pixels[i] = (a shl 24) or 0xFFFFFF
                        }
                    }
                }
                SubjectCutoutEffect.NONE, SubjectCutoutEffect.CHROMATIC_OFFSET -> Unit
            }

            if (downscale) {
                val uBmp = createBitmap(ew, eh, Bitmap.Config.ARGB_8888).also {
                    underlayBmp = it
                    it.setPixels(pixels, 0, ew, 0, 0, ew, eh)
                }
                canvas.drawBitmap(uBmp, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), bmpPaint)
            } else {
                outBmp.setPixels(pixels, 0, w, 0, 0, w, h)
            }
            canvas.drawBitmap(cutoutBmp, 0f, 0f, bmpPaint)
            return outBmp
        } finally {
            workBmp?.recycle()
            underlayBmp?.recycle()
        }
    }

    /**
     * Morphological opening (3x3 erode then 3x3 dilate) + 4-connected island filtering to drop
     * isolated wispy background fragments while retaining coherent primary/secondary subjects.
     */
    internal fun refineMaskGrid(width: Int, height: Int, rawAlpha: FloatArray): FloatArray {
        val count = width * height
        if (width < 3 || height < 3 || rawAlpha.size < count) return rawAlpha

        val fg = BooleanArray(count) { i -> rawAlpha[i] >= 0.52f }
        val eroded = BooleanArray(count)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                var allSet = true
                for (dy in -1..1) {
                    val ny = (y + dy).coerceIn(0, height - 1)
                    val nRow = ny * width
                    for (dx in -1..1) {
                        val nx = (x + dx).coerceIn(0, width - 1)
                        if (!fg[nRow + nx]) {
                            allSet = false
                            break
                        }
                    }
                    if (!allSet) break
                }
                eroded[rowOff + x] = allSet
            }
        }

        val dilated = BooleanArray(count)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                var anySet = false
                for (dy in -1..1) {
                    val ny = (y + dy).coerceIn(0, height - 1)
                    val nRow = ny * width
                    for (dx in -1..1) {
                        val nx = (x + dx).coerceIn(0, width - 1)
                        if (eroded[nRow + nx]) {
                            anySet = true
                            break
                        }
                    }
                    if (anySet) break
                }
                dilated[rowOff + x] = anySet
            }
        }

        val compId = IntArray(count)
        val queue = IntArray(count)
        val compSizes = IntArray(count + 1)
        var nextId = 0
        var maxCompSize = 0
        for (start in 0 until count) {
            if (!dilated[start] || compId[start] != 0) continue
            nextId++
            var head = 0
            var tail = 0
            queue[tail++] = start
            compId[start] = nextId
            var size = 0
            while (head < tail) {
                val cur = queue[head++]
                size++
                val cx = cur % width
                val cy = cur / width
                if (cx > 0) {
                    val n = cur - 1
                    if (dilated[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[tail++] = n
                    }
                }
                if (cx + 1 < width) {
                    val n = cur + 1
                    if (dilated[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[tail++] = n
                    }
                }
                if (cy > 0) {
                    val n = cur - width
                    if (dilated[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[tail++] = n
                    }
                }
                if (cy + 1 < height) {
                    val n = cur + width
                    if (dilated[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[tail++] = n
                    }
                }
            }
            compSizes[nextId] = size
            if (size > maxCompSize) maxCompSize = size
        }

        if (maxCompSize == 0) return rawAlpha
        val minKeep = maxOf(12, (maxCompSize * 0.12f).roundToInt())
        val kept = BooleanArray(count) { i ->
            val cid = compId[i]
            cid > 0 && compSizes[cid] >= minKeep
        }

        val out = FloatArray(count)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val idx = rowOff + x
                if (kept[idx]) {
                    out[idx] = rawAlpha[idx]
                } else {
                    val nearKept = (x > 0 && kept[idx - 1]) ||
                        (x + 1 < width && kept[idx + 1]) ||
                        (y > 0 && kept[idx - width]) ||
                        (y + 1 < height && kept[idx + width])
                    out[idx] = if (nearKept) rawAlpha[idx] * 0.65f else 0f
                }
            }
        }
        return out
    }

    /**
     * 2-pass Chamfer Euclidean-approximate distance transform (outside non-transparent core `alpha >= 96`).
     */
    internal fun computeOutsideDistanceField(
        alpha: ByteArray,
        w: Int,
        h: Int,
        maxDist: Float,
    ): FloatArray {
        val count = w * h
        val inf = maxDist + 4f
        val dist = FloatArray(count) { i ->
            if ((alpha[i].toInt() and 0xFF) >= 96) 0f else inf
        }
        if (w <= 1 || h <= 1) return dist

        val diag = 1.4142135f
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                var d = dist[idx]
                if (d == 0f) continue
                if (x > 0) d = minOf(d, dist[idx - 1] + 1f)
                if (y > 0) {
                    val top = idx - w
                    d = minOf(d, dist[top] + 1f)
                    if (x > 0) d = minOf(d, dist[top - 1] + diag)
                    if (x + 1 < w) d = minOf(d, dist[top + 1] + diag)
                }
                dist[idx] = minOf(d, inf)
            }
        }

        for (y in h - 1 downTo 0) {
            val row = y * w
            for (x in w - 1 downTo 0) {
                val idx = row + x
                var d = dist[idx]
                if (d == 0f) continue
                if (x + 1 < w) d = minOf(d, dist[idx + 1] + 1f)
                if (y + 1 < h) {
                    val bot = idx + w
                    d = minOf(d, dist[bot] + 1f)
                    if (x + 1 < w) d = minOf(d, dist[bot + 1] + diag)
                    if (x > 0) d = minOf(d, dist[bot - 1] + diag)
                }
                dist[idx] = minOf(d, inf)
            }
        }
        return dist
    }

    private fun lightenRgb(argb: Int, mixWhite: Float): Int {
        val t = mixWhite.coerceIn(0f, 1f)
        val r = (((argb ushr 16) and 0xFF) * (1f - t) + 255f * t).roundToInt().coerceIn(0, 255)
        val g = (((argb ushr 8) and 0xFF) * (1f - t) + 255f * t).roundToInt().coerceIn(0, 255)
        val b = ((argb and 0xFF) * (1f - t) + 255f * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private suspend fun trySelfieSegmentation(bmp: Bitmap): MaskGrid? {
        var segmenter: com.google.mlkit.vision.segmentation.Segmenter? = null
        var mlBmp: Bitmap? = null
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        var deferredCloseOnComplete = false
        val releaseNow = {
            if (closed.compareAndSet(false, true)) {
                runCatching { segmenter?.close() }
                runCatching { mlBmp?.recycle() }
            }
        }
        return try {
            val options = SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .enableRawSizeMask()
                .build()
            val client = Segmentation.getClient(options)
            segmenter = client
            val copy = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            mlBmp = copy
            val input = InputImage.fromBitmap(copy, 0)
            val task = client.process(input)
            val mask = try {
                task.awaitTask()
            } catch (e: kotlinx.coroutines.CancellationException) {
                deferredCloseOnComplete = true
                task.addOnCompleteListener { releaseNow() }
                throw e
            }
            val byteBuf = mask.buffer
            byteBuf.order(ByteOrder.nativeOrder())
            byteBuf.rewind()
            val mw = mask.width
            val mh = mask.height
            val floatBuf = byteBuf.asFloatBuffer()
            val count = mw * mh
            val alpha = FloatArray(count)
            val limit = minOf(count, floatBuf.remaining())
            for (i in 0 until limit) {
                alpha[i] = floatBuf.get().coerceIn(0f, 1f)
            }
            MaskGrid(mw, mh, alpha)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            if (!deferredCloseOnComplete) {
                releaseNow()
            }
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { res ->
            if (cont.isActive) cont.resume(res)
        }
        addOnFailureListener { exc ->
            if (cont.isActive) cont.resumeWithException(exc)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }
}
