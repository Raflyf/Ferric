package dev.livelydesk.ferric.ui.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import coil3.size.Size
import coil3.transform.Transformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lightweight downscaled CPU Gaussian blur for Android 9-11 (`API 28-30`) where hardware
 * `android.graphics.RenderEffect` is unavailable. Keeps work on small downscaled bitmaps
 * (`~180-220 px` max dimension) so static sheet/card/player backdrops blur in ~2-4 ms.
 */
object LegacyFrostBlur {
    fun blurDownscaled(
        src: Bitmap,
        maxDim: Int = 200,
        radius: Int = 8,
        saturation: Float = 1.32f,
    ): Bitmap {
        val safeSrc = if (src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false) ?: return src
        } else {
            src
        }
        val ownSafeCopy = safeSrc !== src
        try {
            val w = safeSrc.width.coerceAtLeast(1)
            val h = safeSrc.height.coerceAtLeast(1)
            val scale = if (maxOf(w, h) > maxDim) {
                maxDim.toFloat() / maxOf(w, h).toFloat()
            } else {
                1f
            }
            val bw = (w * scale).roundToInt().coerceAtLeast(8)
            val bh = (h * scale).roundToInt().coerceAtLeast(8)

            val small = createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(small)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                if (kotlin.math.abs(saturation - 1f) > 0.01f) {
                    val matrix = ColorMatrix().apply { setSaturation(saturation) }
                    colorFilter = ColorMatrixColorFilter(matrix)
                }
            }
            canvas.drawBitmap(safeSrc, null, RectF(0f, 0f, bw.toFloat(), bh.toFloat()), paint)

            val r = radius.coerceIn(1, 20)
            val count = bw * bh
            val pxA = IntArray(count)
            val pxB = IntArray(count)
            small.getPixels(pxA, 0, bw, 0, 0, bw, bh)

            val sigma = max(1.0f, r * 0.55f)
            val weights = FloatArray(r * 2 + 1)
            var wSum = 0f
            for (i in -r..r) {
                val weight = exp(-(i * i) / (2f * sigma * sigma))
                weights[i + r] = weight
                wSum += weight
            }
            for (i in weights.indices) weights[i] /= wSum

            // Horizontal pass
            for (y in 0 until bh) {
                val rowOff = y * bw
                for (x in 0 until bw) {
                    var aAcc = 0f
                    var rAcc = 0f
                    var gAcc = 0f
                    var bAcc = 0f
                    for (k in -r..r) {
                        val sx = (x + k).coerceIn(0, bw - 1)
                        val px = pxA[rowOff + sx]
                        val wgt = weights[k + r]
                        aAcc += ((px ushr 24) and 0xFF) * wgt
                        rAcc += ((px ushr 16) and 0xFF) * wgt
                        gAcc += ((px ushr 8) and 0xFF) * wgt
                        bAcc += (px and 0xFF) * wgt
                    }
                    pxB[rowOff + x] = (aAcc.roundToInt().coerceIn(0, 255) shl 24) or
                        (rAcc.roundToInt().coerceIn(0, 255) shl 16) or
                        (gAcc.roundToInt().coerceIn(0, 255) shl 8) or
                        bAcc.roundToInt().coerceIn(0, 255)
                }
            }

            // Vertical pass
            for (x in 0 until bw) {
                for (y in 0 until bh) {
                    var aAcc = 0f
                    var rAcc = 0f
                    var gAcc = 0f
                    var bAcc = 0f
                    for (k in -r..r) {
                        val sy = (y + k).coerceIn(0, bh - 1)
                        val px = pxB[sy * bw + x]
                        val wgt = weights[k + r]
                        aAcc += ((px ushr 24) and 0xFF) * wgt
                        rAcc += ((px ushr 16) and 0xFF) * wgt
                        gAcc += ((px ushr 8) and 0xFF) * wgt
                        bAcc += (px and 0xFF) * wgt
                    }
                    pxA[y * bw + x] = (aAcc.roundToInt().coerceIn(0, 255) shl 24) or
                        (rAcc.roundToInt().coerceIn(0, 255) shl 16) or
                        (gAcc.roundToInt().coerceIn(0, 255) shl 8) or
                        bAcc.roundToInt().coerceIn(0, 255)
                }
            }

            small.setPixels(pxA, 0, bw, 0, 0, bw, bh)
            return small
        } finally {
            if (ownSafeCopy && !safeSrc.isRecycled) {
                safeSrc.recycle()
            }
        }
    }
}

/**
 * Coil image transformation applying fast downscaled Gaussian blur on Android 9-11 where
 * Compose `Modifier.blur()` is a platform no-op.
 */
class LegacyBlurTransformation(
    private val radius: Int = 10,
    private val saturation: Float = 1.16f,
    private val maxDim: Int = 180,
) : Transformation() {
    override val cacheKey: String = "ferric_legacy_blur_${radius}_${(saturation * 100).roundToInt()}_$maxDim"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap =
        withContext(Dispatchers.Default) {
            runCatching {
                LegacyFrostBlur.blurDownscaled(
                    src = input,
                    maxDim = maxDim,
                    radius = radius,
                    saturation = saturation,
                )
            }.getOrDefault(input)
        }
}

/**
 * Captures and blurs a static/semi-static [FerricBackdropState] on Android 9-11 (`API 28-30`)
 * whenever its underlying content records a new version, giving sheets, dialogs, share cards,
 * posters, and Full Player chrome genuine frosted backdrop blur at 0 scroll-frame cost.
 */
@Composable
fun LegacyStaticBackdropBlurEffect(
    backdrop: FerricBackdropState?,
    enabled: Boolean = true,
    debounceMs: Long = 80L,
    blurRadius: Int = 9,
    saturation: Float = 1.34f,
) {
    if (!enabled || backdrop == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return

    val signalChannel = remember(backdrop) { Channel<Unit>(Channel.CONFLATED) }

    DisposableEffect(backdrop) {
        backdrop.legacyBlurConsumers++
        val observer = object : FerricBackdropObserver {
            override fun onBackdropUpdated() {
                signalChannel.trySend(Unit)
            }
        }
        backdrop.attachObserver(observer)
        if (backdrop.hasRecorded) {
            signalChannel.trySend(Unit)
        }
        onDispose {
            backdrop.detachObserver(observer)
            backdrop.legacyBlurConsumers = (backdrop.legacyBlurConsumers - 1).coerceAtLeast(0)
            if (backdrop.legacyBlurConsumers == 0) {
                backdrop.legacyBlurredBitmap = null
                backdrop.legacyBlurredVersion = -1L
            }
        }
    }

    LaunchedEffect(backdrop) {
        if (!backdrop.hasRecorded) {
            withFrameNanos { }
        }
        if (backdrop.hasRecorded && backdrop.legacyBlurredBitmap == null) {
            signalChannel.trySend(Unit)
        }
        for (ignored in signalChannel) {
            if (!backdrop.hasRecorded ||
                backdrop.contentSize.width < 4 ||
                backdrop.contentSize.height < 4
            ) {
                continue
            }
            if (backdrop.legacyBlurredBitmap != null && backdrop.legacyBlurredVersion == backdrop.version) {
                continue
            }
            if (backdrop.legacyBlurredBitmap != null && debounceMs > 0L) {
                delay(debounceMs)
            }
            val targetVersion = backdrop.version
            try {
                val captured = runCatching { backdrop.graphicsLayer.toImageBitmap() }.getOrNull() ?: continue
                val blurred = withContext(Dispatchers.Default) {
                    val androidBmp = captured.asAndroidBitmap()
                    LegacyFrostBlur.blurDownscaled(
                        src = androidBmp,
                        maxDim = 200,
                        radius = blurRadius,
                        saturation = saturation,
                    ).asImageBitmap()
                }
                backdrop.legacyBlurredBitmap = blurred
                backdrop.legacyBlurredVersion = targetVersion
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep rich frosted acrylic fallback on quirky GPU drivers that reject layer readback.
            }
        }
    }
}
