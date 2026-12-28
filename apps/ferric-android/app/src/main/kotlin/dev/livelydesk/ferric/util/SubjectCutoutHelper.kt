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
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class SubjectCutoutEffect(val label: String) {
    NONE("Clean"),
    THIN_LINE("Hairline"),
    NEON_GLOW("Rim Glow"),
    STICKER_BORDER("Sticker"),
    CHROMATIC_OFFSET("Chroma"),
    DOUBLE_OUTLINE("Double"),
}

enum class SubjectDetectionMode(val label: String) {
    FULL_SUBJECT("Full Subject"),
    CENTER_FOCUS("Center Hero"),
}

enum class SubjectCutoutSource {
    MLKIT,
    MLKIT_ENHANCED,
    SALIENT_FALLBACK,
}

data class SubjectCutoutResult(
    val bitmap: Bitmap,
    val source: SubjectCutoutSource,
    val coverageRatio: Float,
)

/**
 * Multi-stage foreground subject extraction engine for Poster depth layering:
 * 1. Proactive Google Play Services ML Kit Subject Segmentation module readiness.
 * 2. Holistic foreground + multi-subject fusion (preserving limbs, hair, props, and companions)
 *    with automatic contrast/exposure-rescued second inference pass for dark/moody photos.
 * 3. Offline perceptual border-color + spatial-prior saliency fallback when GMS/ML Kit is
 *    unavailable or returns empty on stylized artwork.
 * 4. Interior hole filling, proximity-aware component retention, RGB-guided edge snapping,
 *    and foreground color defringing for clean hair/shoulder mattes without halos.
 */
object SubjectCutoutHelper {
    private val mlKitMutex = Mutex()

    internal data class MaskGrid(
        val width: Int,
        val height: Int,
        val alpha: FloatArray,
        val source: SubjectCutoutSource,
    )

    internal data class RawSubjectExtraction(
        val croppedWidth: Int,
        val croppedHeight: Int,
        val workW: Int,
        val workH: Int,
        val workPixels: IntArray,
        val rawMask: MaskGrid,
    )

    private fun align16(value: Int): Int = ((value + 8) and 15.inv()).coerceAtLeast(64)

    suspend fun extractSubjectCutout(
        context: Context,
        croppedBackdrop: Bitmap,
        darkenFraction: Float = 0f,
        mode: SubjectDetectionMode = SubjectDetectionMode.FULL_SUBJECT,
        sensitivity: Float = 0.58f,
        onStatus: ((String) -> Unit)? = null,
    ): Bitmap? = extractSubjectCutoutDetailed(
        context = context,
        croppedBackdrop = croppedBackdrop,
        darkenFraction = darkenFraction,
        mode = mode,
        sensitivity = sensitivity,
        onStatus = onStatus,
    )?.bitmap

    suspend fun extractSubjectCutoutDetailed(
        context: Context,
        croppedBackdrop: Bitmap,
        darkenFraction: Float = 0f,
        mode: SubjectDetectionMode = SubjectDetectionMode.FULL_SUBJECT,
        sensitivity: Float = 0.58f,
        onStatus: ((String) -> Unit)? = null,
    ): SubjectCutoutResult? = withContext(Dispatchers.Default) {
        try {
            extractSubjectCutoutUnsafe(
                context = context,
                croppedBackdrop = croppedBackdrop,
                darkenFraction = darkenFraction,
                mode = mode,
                sensitivity = sensitivity.coerceIn(0f, 1f),
                onStatus = onStatus,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    internal suspend fun extractRawSubjectMask(
        context: Context,
        croppedBackdrop: Bitmap,
        mode: SubjectDetectionMode = SubjectDetectionMode.FULL_SUBJECT,
        onStatus: ((String) -> Unit)? = null,
    ): RawSubjectExtraction? = withContext(Dispatchers.Default) {
        try {
            if (croppedBackdrop.isRecycled) return@withContext null
            val srcW = croppedBackdrop.width.coerceAtLeast(1)
            val srcH = croppedBackdrop.height.coerceAtLeast(1)
            // Keep dimensions <= 768px and strictly 16-pixel aligned so MediaPipe's native
            // drishti_gl_runn shader/TFLite buffers never overrun row strides on ARM64 GPUs.
            val maxSegDim = 768
            val scale = if (maxOf(srcW, srcH) > maxSegDim) {
                maxSegDim.toFloat() / maxOf(srcW, srcH).toFloat()
            } else {
                1f
            }
            val workW = align16((srcW * scale).roundToInt())
            val workH = align16((srcH * scale).roundToInt())
            val workBmp = if (workW != srcW || workH != srcH) {
                Bitmap.createScaledBitmap(croppedBackdrop, workW, workH, true)
            } else {
                croppedBackdrop.copy(Bitmap.Config.ARGB_8888, false) ?: croppedBackdrop
            }
            val workPixels = IntArray(workW * workH)
            workBmp.getPixels(workPixels, 0, workW, 0, 0, workW, workH)

            onStatus?.invoke("Analyzing subject...")
            var grid = tryMultiPassSubjectSegmentation(
                context = context,
                workBmp = workBmp,
                workPixels = workPixels,
                mode = mode,
                onStatus = onStatus,
            )

            // Offline saliency fallback when GMS module isn't available or returns unusable mask
            if (grid == null) {
                onStatus?.invoke("Running smart cutout fallback...")
                grid = extractOfflineSaliencyMask(workPixels, workW, workH, mode)
            }
            val resolvedGrid = grid ?: return@withContext null
            RawSubjectExtraction(
                croppedWidth = srcW,
                croppedHeight = srcH,
                workW = workW,
                workH = workH,
                workPixels = workPixels,
                rawMask = resolvedGrid,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    internal fun renderMatteFromRaw(
        croppedBackdrop: Bitmap,
        raw: RawSubjectExtraction,
        darkenFraction: Float = 0f,
        sensitivity: Float = 0.58f,
    ): SubjectCutoutResult? {
        if (croppedBackdrop.isRecycled) return null
        val srcW = croppedBackdrop.width.coerceAtLeast(1)
        val srcH = croppedBackdrop.height.coerceAtLeast(1)
        val effSensitivity = sensitivity.coerceIn(0f, 1f)
        val resolvedGrid = raw.rawMask

        val refinedMask = refineMaskGrid(
            width = resolvedGrid.width,
            height = resolvedGrid.height,
            rawAlpha = resolvedGrid.alpha,
            sensitivity = effSensitivity,
        )
        val guidedMask = if (resolvedGrid.width == raw.workW && resolvedGrid.height == raw.workH) {
            guidedEdgeRefine(raw.workPixels, refinedMask, raw.workW, raw.workH)
        } else {
            refinedMask
        }

        // Adaptive ramp driven by user sensitivity (default 0.58 => smoothstep 0.30..0.72)
        val lowEdge = (0.48f - effSensitivity * 0.28f).coerceIn(0.18f, 0.48f)
        val highEdge = (lowEdge + 0.36f + (1f - effSensitivity) * 0.08f).coerceIn(lowEdge + 0.24f, 0.88f)
        val fgCount = guidedMask.count { it >= lowEdge + 0.08f }
        val fgRatio = fgCount.toFloat() / guidedMask.size.coerceAtLeast(1).toFloat()
        if (fgRatio < 0.012f || fgRatio > 0.965f) {
            return null
        }

        val outBmp = createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
        val srcPixels = IntArray(srcW * srcH)
        croppedBackdrop.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
        val mw = resolvedGrid.width
        val mh = resolvedGrid.height
        val dimScale = (1f - darkenFraction.coerceIn(0f, 0.85f) * 0.40f).coerceIn(0.45f, 1f)
        val outAlpha = FloatArray(srcW * srcH)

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

                val a00 = guidedMask[mRow0 + x0]
                val a10 = guidedMask[mRow0 + x1]
                val a01 = guidedMask[mRow1 + x0]
                val a11 = guidedMask[mRow1 + x1]
                val rawConf = (a00 * (1f - wx) + a10 * wx) * (1f - wy) +
                    (a01 * (1f - wx) + a11 * wx) * wy
                outAlpha[rowOff + x] = smoothstep(lowEdge, highEdge, rawConf)
            }
        }

        // Foreground edge color decontamination (defringing): pull semi-transparent hair/clothing
        // perimeter RGB toward adjacent solid interior pixels so bright skies leave zero white halo.
        val finalPixels = IntArray(srcW * srcH)
        for (y in 0 until srcH) {
            val rowOff = y * srcW
            for (x in 0 until srcW) {
                val idx = rowOff + x
                val aNorm = outAlpha[idx]
                if (aNorm <= 0.01f) {
                    finalPixels[idx] = Color.TRANSPARENT
                    continue
                }
                val px = srcPixels[idx]
                var r = ((px ushr 16) and 0xFF).toFloat()
                var g = ((px ushr 8) and 0xFF).toFloat()
                var b = (px and 0xFF).toFloat()

                if (aNorm < 0.88f) {
                    var bestA = aNorm
                    var bestPx = px
                    val step = if (srcW >= 640) 2 else 1
                    for (dy in -1..1) {
                        val ny = (y + dy * step).coerceIn(0, srcH - 1)
                        val nRow = ny * srcW
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nx = (x + dx * step).coerceIn(0, srcW - 1)
                            val na = outAlpha[nRow + nx]
                            if (na > bestA) {
                                bestA = na
                                bestPx = srcPixels[nRow + nx]
                            }
                        }
                    }
                    if (bestA > aNorm + 0.14f) {
                        val blend = ((1f - aNorm) * 0.52f).coerceIn(0f, 0.48f)
                        r = r * (1f - blend) + ((bestPx ushr 16) and 0xFF) * blend
                        g = g * (1f - blend) + ((bestPx ushr 8) and 0xFF) * blend
                        b = b * (1f - blend) + (bestPx and 0xFF) * blend
                    }
                }

                val aOut = (aNorm * 255f).roundToInt().coerceIn(0, 255)
                val rOut = (r * dimScale).roundToInt().coerceIn(0, 255)
                val gOut = (g * dimScale).roundToInt().coerceIn(0, 255)
                val bOut = (b * dimScale).roundToInt().coerceIn(0, 255)
                finalPixels[idx] = (aOut shl 24) or (rOut shl 16) or (gOut shl 8) or bOut
            }
        }

        outBmp.setPixels(finalPixels, 0, srcW, 0, 0, srcW, srcH)
        return SubjectCutoutResult(
            bitmap = outBmp,
            source = resolvedGrid.source,
            coverageRatio = fgRatio,
        )
    }

    private suspend fun extractSubjectCutoutUnsafe(
        context: Context,
        croppedBackdrop: Bitmap,
        darkenFraction: Float,
        mode: SubjectDetectionMode,
        sensitivity: Float,
        onStatus: ((String) -> Unit)?,
    ): SubjectCutoutResult? = withContext(Dispatchers.Default) {
        val raw = extractRawSubjectMask(
            context = context,
            croppedBackdrop = croppedBackdrop,
            mode = mode,
            onStatus = onStatus,
        ) ?: return@withContext null
        renderMatteFromRaw(
            croppedBackdrop = croppedBackdrop,
            raw = raw,
            darkenFraction = darkenFraction,
            sensitivity = sensitivity,
        )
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

    private suspend fun tryMultiPassSubjectSegmentation(
        context: Context,
        workBmp: Bitmap,
        workPixels: IntArray,
        mode: SubjectDetectionMode,
        onStatus: ((String) -> Unit)?,
    ): MaskGrid? {
        // Each ML Kit pass runs inside its own isolated, mutex-serialized SubjectSegmenter
        // lifecycle without ever manually recycling Bitmaps passed to MediaPipe's AndroidPacketCreator.
        val primaryMask = runIsolatedMlKitPass(
            context = context,
            bmp = workBmp,
            mode = mode,
            source = SubjectCutoutSource.MLKIT,
            ensureInstalled = true,
            onStatus = onStatus,
        )

        val stats = computeLumaStats(workPixels)
        val primaryRatio = primaryMask?.let { maskCoverage(it.alpha, 0.38f) } ?: 0f
        val needsEnhancedPass = primaryMask == null ||
            primaryRatio < 0.03f ||
            primaryRatio > 0.94f ||
            (primaryRatio < 0.22f && (stats.mean < 0.34f || stats.contrast < 0.16f))

        if (!needsEnhancedPass) {
            return primaryMask
        }

        onStatus?.invoke("Enhancing low-contrast edges...")
        val enhancedBmp = buildContrastEnhancedCopy(workPixels, workBmp.width, workBmp.height, stats)
        val enhancedMask = runIsolatedMlKitPass(
            context = context,
            bmp = enhancedBmp,
            mode = mode,
            source = SubjectCutoutSource.MLKIT_ENHANCED,
            ensureInstalled = false,
            onStatus = null,
        )
        if (enhancedMask == null) return primaryMask
        val enhancedRatio = maskCoverage(enhancedMask.alpha, 0.38f)
        if (primaryMask == null || primaryRatio < 0.02f) {
            return if (enhancedRatio in 0.015f..0.95f) enhancedMask else null
        }
        if (enhancedRatio in 0.02f..0.88f && enhancedRatio > primaryRatio * 1.12f) {
            val fused = FloatArray(primaryMask.alpha.size) { i ->
                max(primaryMask.alpha[i], enhancedMask.alpha[i] * 0.96f)
            }
            return MaskGrid(
                width = primaryMask.width,
                height = primaryMask.height,
                alpha = fused,
                source = SubjectCutoutSource.MLKIT_ENHANCED,
            )
        }
        return primaryMask
    }

    private suspend fun runIsolatedMlKitPass(
        context: Context,
        bmp: Bitmap,
        mode: SubjectDetectionMode,
        source: SubjectCutoutSource,
        ensureInstalled: Boolean,
        onStatus: ((String) -> Unit)?,
    ): MaskGrid? {
        // Private software ARGB_8888 copy owned exclusively by this ML Kit pass.
        // Do NOT call .recycle() manually on `mlCopy`: MediaPipe's AndroidPacketCreator reads
        // Bitmap.mNativePtr asynchronously on drishti_gl_runn; letting GC finalize prevents SEGV_ACCERR.
        val mlCopy = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val w = mlCopy.width
        val h = mlCopy.height
        val count = w * h

        mlKitMutex.lock()
        var unlockHandledByCallback = false
        var client: SubjectSegmenter? = null
        return try {
            // IMPORTANT: Only enable foreground confidence mask. Calling `enableMultipleSubjects(...)`
            // triggers an uncatchable native SIGSEGV/SEGV_ACCERR inside GMS Chimera
            // `dl-MlkitSubjectSegmentation` (265031001) on ARM64 devices regardless of input size.
            val options = SubjectSegmenterOptions.Builder()
                .enableForegroundConfidenceMask()
                .build()
            val segmenter = SubjectSegmentation.getClient(options)
            client = segmenter

            if (ensureInstalled) {
                ensureModuleInstalled(context, segmenter, onStatus)
            }

            val input = InputImage.fromBitmap(mlCopy, 0)
            val task = segmenter.process(input)
            val result = try {
                task.awaitTask()
            } catch (e: CancellationException) {
                // Keep the mutex held and segmenter open until drishti_gl_runn settles!
                unlockHandledByCallback = true
                task.addOnCompleteListener {
                    runCatching { segmenter.close() }
                    mlKitMutex.unlock()
                }
                throw e
            }

            val fgAlpha = result.foregroundConfidenceMask?.let { buf ->
                buf.rewind()
                val arr = FloatArray(count)
                val lim = minOf(count, buf.remaining())
                for (i in 0 until lim) {
                    arr[i] = buf.get().coerceIn(0f, 1f)
                }
                arr
            }

            val filtered = filterMaskByDetectionMode(
                fgAlpha = fgAlpha,
                w = w,
                h = h,
                mode = mode,
            )
            runCatching { segmenter.close() }
            client = null
            filtered?.let { MaskGrid(w, h, it, source) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            runCatching { client?.close() }
            null
        } finally {
            if (!unlockHandledByCallback) {
                mlKitMutex.unlock()
            }
        }
    }

    private suspend fun ensureModuleInstalled(
        context: Context,
        client: SubjectSegmenter,
        onStatus: ((String) -> Unit)?,
    ) {
        val installer = runCatching { ModuleInstall.getClient(context) }.getOrNull() ?: return
        val available = runCatching {
            withTimeoutOrNull(2_000L) {
                installer.areModulesAvailable(client).awaitTask().areModulesAvailable()
            }
        }.getOrNull()
        if (available == true) return

        onStatus?.invoke("Downloading AI Subject model...")
        withTimeoutOrNull(14_000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                var listener: InstallStatusListener? = null
                val statusListener = InstallStatusListener { update ->
                    val state = update.installState
                    val pct = update.progressInfo?.let { info ->
                        if (info.totalBytesToDownload > 0L) {
                            ((info.bytesDownloaded * 100L) / info.totalBytesToDownload).toInt().coerceIn(1, 99)
                        } else {
                            null
                        }
                    }
                    if (pct != null) {
                        onStatus?.invoke("Downloading AI model ($pct%)...")
                    }
                    if (state == ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED ||
                        state == ModuleInstallStatusUpdate.InstallState.STATE_FAILED ||
                        state == ModuleInstallStatusUpdate.InstallState.STATE_CANCELED
                    ) {
                        listener?.let { runCatching { installer.unregisterListener(it) } }
                        if (cont.isActive) {
                            cont.resume(state == ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED)
                        }
                    }
                }
                listener = statusListener
                cont.invokeOnCancellation {
                    runCatching { installer.unregisterListener(statusListener) }
                }
                val req = ModuleInstallRequest.newBuilder()
                    .addApi(client)
                    .setListener(statusListener)
                    .build()
                installer.installModules(req)
                    .addOnSuccessListener { resp ->
                        if (resp.areModulesAlreadyInstalled()) {
                            runCatching { installer.unregisterListener(statusListener) }
                            if (cont.isActive) cont.resume(true)
                        }
                    }
                    .addOnFailureListener {
                        runCatching { installer.unregisterListener(statusListener) }
                        if (cont.isActive) cont.resume(false)
                    }
            }
        }
    }

    /**
     * Pure-Kotlin mode filter over ML Kit's holistic `foregroundConfidenceMask` (avoids GMS
     * `enableMultipleSubjects` native SIGSEGV):
     * - [SubjectDetectionMode.FULL_SUBJECT]: Preserves the complete holistic foreground mask
     *   (all people, limbs, hair, instruments, and companions).
     * - [SubjectDetectionMode.CENTER_FOCUS]: Runs connected-component analysis on foreground
     *   pixels (`>= 0.35`), ranks components by `area * (1 - 0.32 * centerNormDist)`, and keeps
     *   the hero component plus nearby fragments within an 8% padded bbox so wispy hair/hands stay intact.
     */
    internal fun filterMaskByDetectionMode(
        fgAlpha: FloatArray?,
        w: Int,
        h: Int,
        mode: SubjectDetectionMode,
    ): FloatArray? {
        if (fgAlpha == null || w <= 0 || h <= 0 || fgAlpha.size < w * h) return null
        if (mode == SubjectDetectionMode.FULL_SUBJECT) return fgAlpha

        val count = w * h
        val labels = IntArray(count)
        val queue = IntArray(count)
        data class Component(
            val id: Int,
            val area: Int,
            val minX: Int,
            val minY: Int,
            val maxX: Int,
            val maxY: Int,
            val normDist: Float,
            val score: Float,
        )

        val halfW = (w * 0.5f).coerceAtLeast(1f)
        val halfH = (h * 0.5f).coerceAtLeast(1f)
        val components = ArrayList<Component>(8)
        var nextId = 1

        for (start in 0 until count) {
            if (labels[start] != 0 || fgAlpha[start] < 0.35f) continue
            val cid = nextId++
            var head = 0
            var tail = 0
            labels[start] = cid
            queue[tail++] = start
            var area = 0
            var minX = w
            var minY = h
            var maxX = 0
            var maxY = 0
            var sumX = 0.0
            var sumY = 0.0

            while (head < tail) {
                val cur = queue[head++]
                val x = cur % w
                val y = cur / w
                area++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                sumX += x
                sumY += y

                if (x > 0) {
                    val nb = cur - 1
                    if (labels[nb] == 0 && fgAlpha[nb] >= 0.35f) {
                        labels[nb] = cid
                        queue[tail++] = nb
                    }
                }
                if (x + 1 < w) {
                    val nb = cur + 1
                    if (labels[nb] == 0 && fgAlpha[nb] >= 0.35f) {
                        labels[nb] = cid
                        queue[tail++] = nb
                    }
                }
                if (y > 0) {
                    val nb = cur - w
                    if (labels[nb] == 0 && fgAlpha[nb] >= 0.35f) {
                        labels[nb] = cid
                        queue[tail++] = nb
                    }
                }
                if (y + 1 < h) {
                    val nb = cur + w
                    if (labels[nb] == 0 && fgAlpha[nb] >= 0.35f) {
                        labels[nb] = cid
                        queue[tail++] = nb
                    }
                }
            }

            if (area >= 24) {
                val cx = (sumX / area).toFloat()
                val cy = (sumY / area).toFloat()
                val normDist = hypot((cx - halfW) / halfW, (cy - halfH) / halfH).coerceIn(0f, 1.4f)
                val score = area.toFloat() * (1f - 0.32f * normDist)
                components.add(Component(cid, area, minX, minY, maxX, maxY, normDist, score))
            }
        }

        if (components.size <= 1) return fgAlpha

        val primary = components.maxBy { it.score }
        val minKeepArea = (primary.area * 0.16f).roundToInt().coerceAtLeast(24)
        val keepIds = HashSet<Int>()
        var uMinX = w
        var uMinY = h
        var uMaxX = 0
        var uMaxY = 0
        for (c in components) {
            if (c === primary || (c.area >= minKeepArea && c.normDist <= 0.82f)) {
                keepIds.add(c.id)
                if (c.minX < uMinX) uMinX = c.minX
                if (c.minY < uMinY) uMinY = c.minY
                if (c.maxX > uMaxX) uMaxX = c.maxX
                if (c.maxY > uMaxY) uMaxY = c.maxY
            }
        }
        if (keepIds.size == components.size) return fgAlpha

        val padX = ((uMaxX - uMinX + 1) * 0.08f).roundToInt().coerceAtLeast(8)
        val padY = ((uMaxY - uMinY + 1) * 0.08f).roundToInt().coerceAtLeast(8)
        val rx0 = (uMinX - padX).coerceIn(0, w - 1)
        val ry0 = (uMinY - padY).coerceIn(0, h - 1)
        val rx1 = (uMaxX + padX).coerceIn(0, w - 1)
        val ry1 = (uMaxY + padY).coerceIn(0, h - 1)

        val out = FloatArray(count)
        for (y in ry0..ry1) {
            val row = y * w
            for (x in rx0..rx1) {
                val idx = row + x
                val cid = labels[idx]
                out[idx] = when {
                    cid in keepIds -> fgAlpha[idx]
                    cid == 0 -> fgAlpha[idx] * 0.88f
                    else -> 0f
                }
            }
        }
        return out
    }

    private data class LumaStats(
        val mean: Float,
        val contrast: Float,
        val p05: Float,
        val p95: Float,
    )

    private fun computeLumaStats(pixels: IntArray): LumaStats {
        if (pixels.isEmpty()) return LumaStats(0.5f, 0.25f, 0f, 1f)
        val hist = IntArray(256)
        val stride = max(1, pixels.size / 12_000)
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        var i = 0
        while (i < pixels.size) {
            val px = pixels[i]
            val luma = ((px ushr 16) and 0xFF) * 0.299 +
                ((px ushr 8) and 0xFF) * 0.587 +
                (px and 0xFF) * 0.114
            val bin = luma.roundToInt().coerceIn(0, 255)
            hist[bin]++
            val norm = luma / 255.0
            sum += norm
            sumSq += norm * norm
            n++
            i += stride
        }
        val mean = (sum / n.coerceAtLeast(1)).toFloat()
        val variance = (sumSq / n.coerceAtLeast(1) - mean * mean).coerceAtLeast(0.0)
        val p05Target = (n * 0.05).roundToInt()
        val p95Target = (n * 0.95).roundToInt()
        var acc = 0
        var p05 = 0
        var p95 = 255
        var foundLow = false
        for (b in 0..255) {
            acc += hist[b]
            if (!foundLow && acc >= p05Target) {
                p05 = b
                foundLow = true
            }
            if (acc >= p95Target) {
                p95 = b
                break
            }
        }
        return LumaStats(
            mean = mean,
            contrast = sqrt(variance).toFloat(),
            p05 = p05 / 255f,
            p95 = p95 / 255f,
        )
    }

    /**
     * Auto-exposes and stretches contrast on a private working bitmap sent to ML Kit when the
     * original photo is dark, moody, backlit, or low-contrast. Original RGB stays untouched.
     */
    private fun buildContrastEnhancedCopy(
        pixels: IntArray,
        w: Int,
        h: Int,
        stats: LumaStats,
    ): Bitmap {
        val lo = (stats.p05 * 255f).coerceIn(0f, 180f)
        val hi = (stats.p95 * 255f).coerceAtLeast(lo + 28f).coerceAtMost(255f)
        val invSpan = 1f / (hi - lo).coerceAtLeast(1f)
        val gamma = when {
            stats.mean < 0.24f -> 0.58f
            stats.mean < 0.36f -> 0.72f
            stats.mean > 0.78f -> 1.25f
            else -> 0.86f
        }
        val lut = IntArray(256) { v ->
            val norm = ((v - lo) * invSpan).coerceIn(0f, 1f)
            (norm.pow(gamma) * 255f).roundToInt().coerceIn(0, 255)
        }
        val outPx = IntArray(pixels.size) { i ->
            val px = pixels[i]
            val r = lut[(px ushr 16) and 0xFF]
            val g = lut[(px ushr 8) and 0xFF]
            val b = lut[px and 0xFF]
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPx, 0, w, 0, 0, w, h)
        }
    }

    /**
     * Offline zero-dependency salient-foreground estimator (perceptual YCbCr border palette +
     * spatial center-portrait prior). Runs only when GMS/ML Kit Subject Segmentation is absent
     * or fails to locate a subject on stylized artwork.
     */
    internal fun extractOfflineSaliencyMask(
        pixels: IntArray,
        w: Int,
        h: Int,
        mode: SubjectDetectionMode = SubjectDetectionMode.FULL_SUBJECT,
    ): MaskGrid? {
        if (w < 16 || h < 16 || pixels.size < w * h) return null
        // Downsample to <= 160px for fast multi-cluster border modeling, then upsample smoothly.
        val maxS = 160
        val ratio = if (max(w, h) > maxS) maxS.toFloat() / max(w, h).toFloat() else 1f
        val sw = (w * ratio).roundToInt().coerceAtLeast(16)
        val sh = (h * ratio).roundToInt().coerceAtLeast(16)

        val yArr = FloatArray(sw * sh)
        val cbArr = FloatArray(sw * sh)
        val crArr = FloatArray(sw * sh)
        for (y in 0 until sh) {
            val sy = ((y.toFloat() / sh) * h).toInt().coerceIn(0, h - 1)
            val sRow = sy * w
            val dRow = y * sw
            for (x in 0 until sw) {
                val sx = ((x.toFloat() / sw) * w).toInt().coerceIn(0, w - 1)
                val px = pixels[sRow + sx]
                val r = ((px ushr 16) and 0xFF) / 255f
                val g = ((px ushr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                yArr[dRow + x] = 0.299f * r + 0.587f * g + 0.114f * b
                cbArr[dRow + x] = -0.1687f * r - 0.3313f * g + 0.5f * b
                crArr[dRow + x] = 0.5f * r - 0.4187f * g - 0.0813f * b
            }
        }

        // Collect representative border swatches along top, left, and right edges (portraits often
        // touch the bottom edge, so weight bottom border samples lightly).
        val bgY = FloatArray(24)
        val bgCb = FloatArray(24)
        val bgCr = FloatArray(24)
        var bgCount = 0
        fun addSwatch(ix: Int, iy: Int) {
            if (bgCount >= bgY.size) return
            val idx = iy.coerceIn(0, sh - 1) * sw + ix.coerceIn(0, sw - 1)
            bgY[bgCount] = yArr[idx]
            bgCb[bgCount] = cbArr[idx]
            bgCr[bgCount] = crArr[idx]
            bgCount++
        }
        val topY = (sh * 0.04f).roundToInt()
        val leftX = (sw * 0.04f).roundToInt()
        val rightX = (sw * 0.96f).roundToInt()
        for (k in 0 until 8) {
            val tx = ((k + 0.5f) / 8f * sw).roundToInt()
            addSwatch(tx, topY)
        }
        for (k in 0 until 8) {
            val ty = ((k + 0.5f) / 8f * (sh * 0.85f)).roundToInt()
            addSwatch(leftX, ty)
            addSwatch(rightX, ty)
        }

        val rawSal = FloatArray(sw * sh)
        var maxSal = 1e-4f
        val sigmaX = if (mode == SubjectDetectionMode.CENTER_FOCUS) 0.40f else 0.54f
        val sigmaY = if (mode == SubjectDetectionMode.CENTER_FOCUS) 0.48f else 0.62f
        for (y in 0 until sh) {
            val ny = (y.toFloat() / sh - 0.56f) / sigmaY
            val row = y * sw
            for (x in 0 until sw) {
                val nx = (x.toFloat() / sw - 0.50f) / sigmaX
                val idx = row + x
                val py = yArr[idx]
                val pcb = cbArr[idx]
                val pcr = crArr[idx]
                var minDistSq = Float.POSITIVE_INFINITY
                for (c in 0 until bgCount) {
                    val dy = (py - bgY[c]) * 0.9f
                    val dcb = (pcb - bgCb[c]) * 1.45f
                    val dcr = (pcr - bgCr[c]) * 1.45f
                    val d2 = dy * dy + dcb * dcb + dcr * dcr
                    if (d2 < minDistSq) minDistSq = d2
                }
                val colorSal = sqrt(minDistSq).coerceIn(0f, 1.2f)
                val spatialPrior = 0.25f + 0.75f * exp(-(nx * nx + ny * ny) * 0.75f)
                val sal = colorSal * spatialPrior
                rawSal[idx] = sal
                if (sal > maxSal) maxSal = sal
            }
        }
        if (maxSal < 0.08f) return null

        // Normalize saliency and map softly into [0, 1] confidence around adaptive threshold
        var sumSal = 0f
        for (i in rawSal.indices) {
            rawSal[i] = (rawSal[i] / maxSal).coerceIn(0f, 1f)
            sumSal += rawSal[i]
        }
        val meanSal = sumSal / rawSal.size
        val thresh = (meanSal * 1.18f).coerceIn(0.24f, 0.56f)
        val confSmall = FloatArray(sw * sh) { i ->
            smoothstep((thresh - 0.14f).coerceAtLeast(0.05f), (thresh + 0.20f).coerceAtMost(0.95f), rawSal[i])
        }
        val cov = maskCoverage(confSmall, 0.45f)
        if (cov < 0.04f || cov > 0.80f) return null

        // Bilinearly upsample to (w, h) so guidedEdgeRefine snaps edges to full resolution
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val fy = if (h <= 1) 0f else (y.toFloat() / (h - 1)) * (sh - 1)
            val y0 = fy.toInt().coerceIn(0, sh - 1)
            val y1 = (y0 + 1).coerceIn(0, sh - 1)
            val wy = fy - y0
            val r0 = y0 * sw
            val r1 = y1 * sw
            val dRow = y * w
            for (x in 0 until w) {
                val fx = if (w <= 1) 0f else (x.toFloat() / (w - 1)) * (sw - 1)
                val x0 = fx.toInt().coerceIn(0, sw - 1)
                val x1 = (x0 + 1).coerceIn(0, sw - 1)
                val wx = fx - x0
                out[dRow + x] = (confSmall[r0 + x0] * (1f - wx) + confSmall[r0 + x1] * wx) * (1f - wy) +
                    (confSmall[r1 + x0] * (1f - wx) + confSmall[r1 + x1] * wx) * wy
            }
        }
        return MaskGrid(w, h, out, SubjectCutoutSource.SALIENT_FALLBACK)
    }

    private fun maskCoverage(alpha: FloatArray, threshold: Float): Float {
        if (alpha.isEmpty()) return 0f
        var count = 0
        for (a in alpha) {
            if (a >= threshold) count++
        }
        return count.toFloat() / alpha.size.toFloat()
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
     * Structure-preserving mask refinement:
     * 1. Gentle neighbor speckle despeckle (preserves thin hair/fingers unlike full 3x3 erosion).
     * 2. Flood-fill enclosed interior holes inside the subject silhouette so dark patches on
     *    clothing/faces never leave Swiss-cheese cutouts.
     * 3. Connected-component cleanup that drops isolated noise specks/distant fragments while
     *    retaining secondary subjects and nearby limbs/hands/props.
     */
    internal fun refineMaskGrid(
        width: Int,
        height: Int,
        rawAlpha: FloatArray,
        sensitivity: Float = 0.58f,
    ): FloatArray {
        val count = width * height
        if (width < 3 || height < 3 || rawAlpha.size < count) return rawAlpha

        val coreThresh = (0.46f - sensitivity.coerceIn(0f, 1f) * 0.18f).coerceIn(0.24f, 0.48f)
        val fg = BooleanArray(count) { i -> rawAlpha[i] >= coreThresh }

        // Remove isolated 1-2px noise without eroding thin foreground contours (hair/fingers)
        val cleaned = BooleanArray(count)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val idx = rowOff + x
                if (!fg[idx]) continue
                var neighbors = 0
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until height) continue
                    val nRow = ny * width
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx in 0 until width && fg[nRow + nx]) neighbors++
                    }
                }
                cleaned[idx] = neighbors >= 3
            }
        }

        // Fill enclosed interior holes (background pockets completely surrounded by subject)
        val outside = BooleanArray(count)
        val queue = IntArray(count)
        var qHead = 0
        var qTail = 0
        for (x in 0 until width) {
            val top = x
            if (!cleaned[top] && !outside[top]) {
                outside[top] = true
                queue[qTail++] = top
            }
            val bot = (height - 1) * width + x
            if (!cleaned[bot] && !outside[bot]) {
                outside[bot] = true
                queue[qTail++] = bot
            }
        }
        for (y in 1 until height - 1) {
            val left = y * width
            if (!cleaned[left] && !outside[left]) {
                outside[left] = true
                queue[qTail++] = left
            }
            val right = left + (width - 1)
            if (!cleaned[right] && !outside[right]) {
                outside[right] = true
                queue[qTail++] = right
            }
        }
        while (qHead < qTail) {
            val cur = queue[qHead++]
            val cx = cur % width
            val cy = cur / width
            if (cx > 0) {
                val n = cur - 1
                if (!cleaned[n] && !outside[n]) {
                    outside[n] = true
                    queue[qTail++] = n
                }
            }
            if (cx + 1 < width) {
                val n = cur + 1
                if (!cleaned[n] && !outside[n]) {
                    outside[n] = true
                    queue[qTail++] = n
                }
            }
            if (cy > 0) {
                val n = cur - width
                if (!cleaned[n] && !outside[n]) {
                    outside[n] = true
                    queue[qTail++] = n
                }
            }
            if (cy + 1 < height) {
                val n = cur + width
                if (!cleaned[n] && !outside[n]) {
                    outside[n] = true
                    queue[qTail++] = n
                }
            }
        }

        // Only fill enclosed pockets that are genuinely small/medium holes (not huge background frames)
        var holeCount = 0
        for (i in 0 until count) {
            if (!cleaned[i] && !outside[i]) holeCount++
        }
        val fillHoles = holeCount > 0 && holeCount <= (count * 0.14f).roundToInt()
        val solid = BooleanArray(count) { i -> cleaned[i] || (fillHoles && !outside[i]) }

        // Label 4-connected components + bounding boxes to preserve nearby limbs & real secondary subjects
        val compId = IntArray(count)
        val compSizes = IntArray(count + 1)
        val compMinX = IntArray(count + 1) { width }
        val compMaxX = IntArray(count + 1) { 0 }
        val compMinY = IntArray(count + 1) { height }
        val compMaxY = IntArray(count + 1) { 0 }
        var nextId = 0
        var maxCompId = 0
        var maxCompSize = 0

        for (start in 0 until count) {
            if (!solid[start] || compId[start] != 0) continue
            nextId++
            qHead = 0
            qTail = 0
            queue[qTail++] = start
            compId[start] = nextId
            var size = 0
            var minX = width
            var maxX = 0
            var minY = height
            var maxY = 0
            while (qHead < qTail) {
                val cur = queue[qHead++]
                size++
                val cx = cur % width
                val cy = cur / width
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                if (cx > 0) {
                    val n = cur - 1
                    if (solid[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[qTail++] = n
                    }
                }
                if (cx + 1 < width) {
                    val n = cur + 1
                    if (solid[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[qTail++] = n
                    }
                }
                if (cy > 0) {
                    val n = cur - width
                    if (solid[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[qTail++] = n
                    }
                }
                if (cy + 1 < height) {
                    val n = cur + width
                    if (solid[n] && compId[n] == 0) {
                        compId[n] = nextId
                        queue[qTail++] = n
                    }
                }
            }
            compSizes[nextId] = size
            compMinX[nextId] = minX
            compMaxX[nextId] = maxX
            compMinY[nextId] = minY
            compMaxY[nextId] = maxY
            if (size > maxCompSize) {
                maxCompSize = size
                maxCompId = nextId
            }
        }

        if (maxCompSize == 0) return rawAlpha
        val keepComp = BooleanArray(nextId + 1)
        val secondaryThreshold = maxOf(14, (maxCompSize * 0.08f).roundToInt())
        val nearMargin = maxOf(3, min(width, height) / 36)
        val pMinX = compMinX[maxCompId] - nearMargin
        val pMaxX = compMaxX[maxCompId] + nearMargin
        val pMinY = compMinY[maxCompId] - nearMargin
        val pMaxY = compMaxY[maxCompId] + nearMargin
        val nearMinSize = maxOf(10, (maxCompSize * 0.008f).roundToInt())

        for (cid in 1..nextId) {
            val sz = compSizes[cid]
            val nearPrimary = compMaxX[cid] >= pMinX && compMinX[cid] <= pMaxX &&
                compMaxY[cid] >= pMinY && compMinY[cid] <= pMaxY
            keepComp[cid] = cid == maxCompId ||
                sz >= secondaryThreshold ||
                (nearPrimary && sz >= nearMinSize)
        }

        val kept = BooleanArray(count) { i ->
            val cid = compId[i]
            cid > 0 && keepComp[cid]
        }

        val out = FloatArray(count)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val idx = rowOff + x
                if (kept[idx]) {
                    // Sealed interior holes receive strong interior confidence; regular pixels preserve soft ML alpha.
                    out[idx] = if (!cleaned[idx] && fillHoles && !outside[idx]) {
                        max(rawAlpha[idx], 0.92f)
                    } else {
                        rawAlpha[idx]
                    }
                } else {
                    // Preserve soft 2px anti-aliased feather halo adjacent to kept foreground so hair stays silky.
                    val near1 = (x > 0 && kept[idx - 1]) ||
                        (x + 1 < width && kept[idx + 1]) ||
                        (y > 0 && kept[idx - width]) ||
                        (y + 1 < height && kept[idx + width])
                    val near2 = !near1 && (
                        (x > 1 && kept[idx - 2]) ||
                            (x + 2 < width && kept[idx + 2]) ||
                            (y > 1 && kept[idx - 2 * width]) ||
                            (y + 2 < height && kept[idx + 2 * width])
                        )
                    out[idx] = when {
                        near1 -> rawAlpha[idx] * 0.90f
                        near2 -> rawAlpha[idx] * 0.55f
                        else -> 0f
                    }
                }
            }
        }
        return out
    }

    /**
     * Fast edge-aware joint bilateral filter on boundary transition pixels ONLY (`0.04 < a < 0.96`).
     * Snaps soft ML Kit boundaries directly onto crisp RGB hair, shoulder, and garment edges with
     * minimal CPU cost because interior/background pixels are untouched.
     */
    internal fun guidedEdgeRefine(
        rgbPixels: IntArray,
        mask: FloatArray,
        w: Int,
        h: Int,
    ): FloatArray {
        val count = w * h
        if (w < 5 || h < 5 || rgbPixels.size < count || mask.size < count) return mask
        val out = mask.copyOf()
        val invColorSigmaSq = 1f / (2f * 24f * 24f)

        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                val idx = row + x
                val aCenter = mask[idx]
                if (aCenter <= 0.03f || aCenter >= 0.96f) continue
                val cPx = rgbPixels[idx]
                val cr = (cPx ushr 16) and 0xFF
                val cg = (cPx ushr 8) and 0xFF
                val cb = cPx and 0xFF

                var wSum = 1.0f
                var aSum = aCenter
                for (dy in -2..2) {
                    val nRow = (y + dy) * w
                    for (dx in -2..2) {
                        if (dx == 0 && dy == 0) continue
                        val nIdx = nRow + (x + dx)
                        val nPx = rgbPixels[nIdx]
                        val dr = ((nPx ushr 16) and 0xFF) - cr
                        val dg = ((nPx ushr 8) and 0xFF) - cg
                        val db = (nPx and 0xFF) - cb
                        val colorDistSq = (dr * dr + dg * dg + db * db).toFloat()
                        val spatial = if (abs(dx) <= 1 && abs(dy) <= 1) 1.0f else 0.45f
                        val weight = spatial * exp(-colorDistSq * invColorSigmaSq)
                        wSum += weight
                        aSum += mask[nIdx] * weight
                    }
                }
                out[idx] = (aSum / wSum).coerceIn(0f, 1f)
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
