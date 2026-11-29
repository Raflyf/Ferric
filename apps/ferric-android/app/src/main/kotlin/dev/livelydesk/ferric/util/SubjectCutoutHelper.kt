package dev.livelydesk.ferric.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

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

            val fgCount = grid.alpha.count { it >= 0.45f }
            val fgRatio = fgCount.toFloat() / grid.alpha.size.coerceAtLeast(1).toFloat()
            if (fgRatio < 0.015f || fgRatio > 0.96f) {
                return@withContext null
            }

            // Build cutout on target source resolution with smooth bilinear confidence feathering
            // so hair and object edges blend naturally in front of floating Glass cards.
            val outBmp = createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
            val srcPixels = IntArray(srcW * srcH)
            croppedBackdrop.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
            val mw = grid.width
            val mh = grid.height
            val mask = grid.alpha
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

                    val a00 = mask[mRow0 + x0]
                    val a10 = mask[mRow0 + x1]
                    val a01 = mask[mRow1 + x0]
                    val a11 = mask[mRow1 + x1]
                    val rawConf = (a00 * (1f - wx) + a10 * wx) * (1f - wy) +
                        (a01 * (1f - wx) + a11 * wx) * wy

                    val alphaNorm = smoothstep(0.40f, 0.76f, rawConf)
                    if (alphaNorm <= 0.01f) {
                        srcPixels[rowOff + x] = Color.TRANSPARENT
                    } else {
                        val px = srcPixels[rowOff + x]
                        val aOut = (alphaNorm * 255f).roundToInt().coerceIn(0, 255)
                        val rOut = (((px ushr 16) and 0xFF) * dimScale).roundToInt().coerceIn(0, 255)
                        val gOut = (((px ushr 8) and 0xFF) * dimScale).roundToInt().coerceIn(0, 255)
                        val bOut = ((px and 0xFF) * dimScale).roundToInt().coerceIn(0, 255)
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
        return try {
            val options = SubjectSegmenterOptions.Builder()
                .enableForegroundConfidenceMask()
                .build()
            val client = SubjectSegmentation.getClient(options)
            segmenter = client
            val input = InputImage.fromBitmap(bmp, 0)
            val result = client.process(input).awaitTask()
            val maskBuf = result.foregroundConfidenceMask ?: return null
            maskBuf.rewind()
            val w = bmp.width
            val h = bmp.height
            val count = w * h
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
            runCatching { segmenter?.close() }
        }
    }

    private suspend fun trySelfieSegmentation(bmp: Bitmap): MaskGrid? {
        var segmenter: com.google.mlkit.vision.segmentation.Segmenter? = null
        return try {
            val options = SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .enableRawSizeMask()
                .build()
            val client = Segmentation.getClient(options)
            segmenter = client
            val input = InputImage.fromBitmap(bmp, 0)
            val mask = client.process(input).awaitTask()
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
            runCatching { segmenter?.close() }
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
