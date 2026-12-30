package dev.livelydesk.ferric.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import kotlin.math.roundToInt

/**
 * Reusable pixel scratch buffers for [LegacyFrostBlur.blurDownscaled] so live Android 9-11
 * backdrop updates perform zero per-frame `IntArray` or `Paint` allocations.
 */
class LegacyBlurScratch {
    var pxA: IntArray = IntArray(0)
    var pxB: IntArray = IntArray(0)
    private var cachedSat: Float = Float.NaN
    private var cachedPaint: Paint? = null

    fun ensureCapacity(count: Int) {
        if (pxA.size < count) {
            pxA = IntArray(count)
            pxB = IntArray(count)
        }
    }

    fun paintForSaturation(saturation: Float): Paint {
        val existing = cachedPaint
        if (existing != null && kotlin.math.abs(cachedSat - saturation) <= 0.005f) {
            return existing
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            if (kotlin.math.abs(saturation - 1f) > 0.01f) {
                val matrix = ColorMatrix().apply { setSaturation(saturation) }
                colorFilter = ColorMatrixColorFilter(matrix)
            }
        }
        cachedSat = saturation
        cachedPaint = paint
        return paint
    }
}

/**
 * Lightweight downscaled CPU blur for Android 9-11 (`API 28-30`) where hardware
 * `android.graphics.RenderEffect` is unavailable. Uses a 2-pass O(1) sliding-window integer
 * box blur on small downscaled bitmaps (`~144-200 px` max dimension) for sub-millisecond updates.
 */
object LegacyFrostBlur {
    fun blurDownscaled(
        src: Bitmap,
        maxDim: Int = 200,
        radius: Int = 8,
        saturation: Float = 1.32f,
        scratch: LegacyBlurScratch? = null,
    ): Bitmap? {
        val safeSrc = if (src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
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
            val paint = scratch?.paintForSaturation(saturation)
                ?: Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    if (kotlin.math.abs(saturation - 1f) > 0.01f) {
                        val matrix = ColorMatrix().apply { setSaturation(saturation) }
                        colorFilter = ColorMatrixColorFilter(matrix)
                    }
                }
            canvas.drawBitmap(safeSrc, null, RectF(0f, 0f, bw.toFloat(), bh.toFloat()), paint)

            val count = bw * bh
            val pxA: IntArray
            val pxB: IntArray
            if (scratch != null) {
                scratch.ensureCapacity(count)
                pxA = scratch.pxA
                pxB = scratch.pxB
            } else {
                pxA = IntArray(count)
                pxB = IntArray(count)
            }
            small.getPixels(pxA, 0, bw, 0, 0, bw, bh)

            // 2-pass separable sliding-window box blur approximates Gaussian with O(1) taps per pixel.
            val r = (radius * 0.55f).roundToInt().coerceIn(1, 12)
            boxBlurHorizontal(pxA, pxB, bw, bh, r)
            boxBlurVertical(pxB, pxA, bw, bh, r)
            boxBlurHorizontal(pxA, pxB, bw, bh, r)
            boxBlurVertical(pxB, pxA, bw, bh, r)

            small.setPixels(pxA, 0, bw, 0, 0, bw, bh)
            return small
        } finally {
            if (ownSafeCopy && !safeSrc.isRecycled) {
                safeSrc.recycle()
            }
        }
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val win = 2 * r + 1
        for (y in 0 until h) {
            val rowOff = y * w
            val firstPx = src[rowOff]
            var aSum = ((firstPx ushr 24) and 0xFF) * (r + 1)
            var rSum = ((firstPx ushr 16) and 0xFF) * (r + 1)
            var gSum = ((firstPx ushr 8) and 0xFF) * (r + 1)
            var bSum = (firstPx and 0xFF) * (r + 1)
            for (k in 1..r) {
                val px = src[rowOff + k.coerceAtMost(w - 1)]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until w) {
                dst[rowOff + x] = ((aSum / win) shl 24) or
                    ((rSum / win) shl 16) or
                    ((gSum / win) shl 8) or
                    (bSum / win)
                val addPx = src[rowOff + (x + r + 1).coerceAtMost(w - 1)]
                val subPx = src[rowOff + (x - r).coerceAtLeast(0)]
                aSum += ((addPx ushr 24) and 0xFF) - ((subPx ushr 24) and 0xFF)
                rSum += ((addPx ushr 16) and 0xFF) - ((subPx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((subPx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (subPx and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val win = 2 * r + 1
        for (x in 0 until w) {
            val firstPx = src[x]
            var aSum = ((firstPx ushr 24) and 0xFF) * (r + 1)
            var rSum = ((firstPx ushr 16) and 0xFF) * (r + 1)
            var gSum = ((firstPx ushr 8) and 0xFF) * (r + 1)
            var bSum = (firstPx and 0xFF) * (r + 1)
            for (k in 1..r) {
                val px = src[k.coerceAtMost(h - 1) * w + x]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((aSum / win) shl 24) or
                    ((rSum / win) shl 16) or
                    ((gSum / win) shl 8) or
                    (bSum / win)
                val addPx = src[(y + r + 1).coerceAtMost(h - 1) * w + x]
                val subPx = src[(y - r).coerceAtLeast(0) * w + x]
                aSum += ((addPx ushr 24) and 0xFF) - ((subPx ushr 24) and 0xFF)
                rSum += ((addPx ushr 16) and 0xFF) - ((subPx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((subPx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (subPx and 0xFF)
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
            dev.livelydesk.ferric.core.runCatchingCancelSafe {
                LegacyFrostBlur.blurDownscaled(
                    src = input,
                    maxDim = maxDim,
                    radius = radius,
                    saturation = saturation,
                ) ?: input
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
    paused: Boolean = false,
    debounceMs: Long = 80L,
    throttleMs: Long = 0L,
    blurRadius: Int = 9,
    saturation: Float = 1.34f,
    maxDim: Int = 200,
) {
    if (!enabled || backdrop == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return

    val currentThrottleMs by rememberUpdatedState(throttleMs)
    val currentDebounceMs by rememberUpdatedState(debounceMs)
    val currentPaused by rememberUpdatedState(paused)
    val signalChannel = remember(backdrop) { Channel<Unit>(Channel.CONFLATED) }

    DisposableEffect(backdrop) {
        backdrop.legacyBlurConsumers++
        var lastSignaledVersion = -1L
        val observer = object : FerricBackdropObserver {
            override fun onBackdropUpdated() {
                val ver = backdrop.version
                if (!currentPaused && ver != lastSignaledVersion) {
                    lastSignaledVersion = ver
                    signalChannel.trySend(Unit)
                }
            }
        }
        backdrop.attachObserver(observer)
        if (!currentPaused && backdrop.hasRecorded) {
            lastSignaledVersion = backdrop.version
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

    LaunchedEffect(backdrop, paused) {
        if (!paused && backdrop.hasRecorded && backdrop.legacyBlurredVersion != backdrop.version) {
            signalChannel.trySend(Unit)
        }
    }

    LaunchedEffect(backdrop, blurRadius, saturation, maxDim) {
        if (!backdrop.hasRecorded) {
            withFrameNanos { }
        }
        if (!currentPaused && backdrop.hasRecorded && backdrop.legacyBlurredBitmap == null) {
            signalChannel.trySend(Unit)
        }
        var lastCaptureEndMs = 0L
        val scratch = LegacyBlurScratch()
        for (ignored in signalChannel) {
            if (currentPaused ||
                !backdrop.hasRecorded ||
                backdrop.contentSize.width < 4 ||
                backdrop.contentSize.height < 4
            ) {
                continue
            }
            if (backdrop.legacyBlurredBitmap != null && backdrop.legacyBlurredVersion == backdrop.version) {
                continue
            }
            if (backdrop.legacyBlurredBitmap != null) {
                val activeThrottle = currentThrottleMs
                val activeDebounce = currentDebounceMs
                if (activeThrottle > 0L) {
                    val elapsed = SystemClock.uptimeMillis() - lastCaptureEndMs
                    val waitMs = activeThrottle - elapsed
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                } else if (activeDebounce > 0L) {
                    delay(activeDebounce)
                }
            }
            if (currentPaused) {
                continue
            }
            val targetVersion = backdrop.version
            try {
                val captured = backdrop.graphicsLayer.toImageBitmap()
                val blurred = withContext(Dispatchers.Default) {
                    val androidBmp = captured.asAndroidBitmap()
                    val blurredBmp = LegacyFrostBlur.blurDownscaled(
                        src = androidBmp,
                        maxDim = maxDim,
                        radius = blurRadius,
                        saturation = saturation,
                        scratch = scratch,
                    )
                    if (blurredBmp !== androidBmp && !androidBmp.isRecycled) {
                        androidBmp.recycle()
                    }
                    blurredBmp?.asImageBitmap()
                }
                if (blurred != null) {
                    backdrop.legacyBlurredBitmap = blurred
                    backdrop.legacyBlurredVersion = targetVersion
                    backdrop.staticShaderRevision++
                    backdrop.staticShaderReadyTick.value = backdrop.staticShaderRevision
                    backdrop.notifyObservers(scheduleDeferred = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep rich frosted acrylic fallback on quirky GPU drivers that reject layer readback.
            } finally {
                lastCaptureEndMs = SystemClock.uptimeMillis()
            }
        }
    }
}

/**
 * Captures the native-resolution hardware-blurred [FerricBackdropState.preBlurredLayer] into a
 * shared `BitmapShader` on Android 13+ (API 33+) whenever [backdrop] updates (custom photo, cover
 * change, theme change), delivering 1:1 crystal-clear GPU Gaussian optical Liquid Glass across
 * every card, pill, and list row with 0 per-card GraphicsLayers/FBOs during 120 FPS scroll.
 */
@Composable
fun StaticLiquidGlassShaderEffect(
    backdrop: FerricBackdropState?,
    enabled: Boolean = true,
    paused: Boolean = false,
    debounceMs: Long = 120L,
    blurRadius: Int = 2,
    saturation: Float = 1.56f,
    maxDim: Int = 1080,
) {
    if (!enabled ||
        backdrop == null ||
        !backdrop.usesStaticShader ||
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    ) {
        return
    }

    val currentDebounceMs by rememberUpdatedState(debounceMs)
    val currentPaused by rememberUpdatedState(paused)
    val signalChannel = remember(backdrop) { Channel<Unit>(Channel.CONFLATED) }

    DisposableEffect(backdrop) {
        backdrop.staticShaderConsumers++
        var lastSignaledVersion = -1L
        val observer = object : FerricBackdropObserver {
            override fun onBackdropUpdated() {
                val ver = backdrop.version
                if (!currentPaused && ver != lastSignaledVersion) {
                    lastSignaledVersion = ver
                    signalChannel.trySend(Unit)
                }
            }
        }
        backdrop.attachObserver(observer)
        if (!currentPaused && backdrop.hasRecorded) {
            lastSignaledVersion = backdrop.version
            signalChannel.trySend(Unit)
        }
        onDispose {
            backdrop.detachObserver(observer)
            backdrop.staticShaderConsumers = (backdrop.staticShaderConsumers - 1).coerceAtLeast(0)
            if (backdrop.staticShaderConsumers == 0) {
                backdrop.staticBlurredShader = null
                backdrop.staticShaderVersion = -1L
            }
        }
    }

    LaunchedEffect(backdrop, paused) {
        if (!paused && backdrop.hasRecorded && backdrop.staticShaderVersion != backdrop.version) {
            signalChannel.trySend(Unit)
        }
    }

    LaunchedEffect(backdrop, blurRadius, saturation, maxDim) {
        if (!backdrop.hasRecorded) {
            withFrameNanos { }
        }
        if (!currentPaused && backdrop.hasRecorded && backdrop.staticBlurredShader == null) {
            signalChannel.trySend(Unit)
        }
        val scratch = LegacyBlurScratch()
        for (ignored in signalChannel) {
            if (currentPaused ||
                !backdrop.hasRecorded ||
                backdrop.contentSize.width < 4 ||
                backdrop.contentSize.height < 4
            ) {
                continue
            }
            if (backdrop.staticBlurredShader != null && backdrop.staticShaderVersion == backdrop.version) {
                continue
            }
            if (backdrop.staticBlurredShader != null && currentDebounceMs > 0L) {
                delay(currentDebounceMs)
            }
            if (currentPaused) {
                continue
            }
            val targetVersion = backdrop.version
            val targetSize = backdrop.contentSize
            try {
                val preLayer = backdrop.preBlurredLayer
                if (preLayer != null && !backdrop.isPreBlurred) {
                    // `releaseCaches()` cleared the hardware pre-blur layer while backgrounded;
                    // trigger a fresh 1:1 GPU pre-blur capture instead of falling back to CPU blur.
                    backdrop.requestRefresh()
                    continue
                }
                val hwPreBlurred = backdrop.isPreBlurred && preLayer != null
                val sourceLayer = if (hwPreBlurred) preLayer else backdrop.graphicsLayer
                val captured = sourceLayer.toImageBitmap()
                val shader = withContext(Dispatchers.Default) {
                    val androidBmp = captured.asAndroidBitmap()
                    val finalBmp = if (hwPreBlurred) {
                        // 1:1 native-resolution GPU hardware Gaussian blur + saturation (zero downscale!)
                        androidBmp
                    } else {
                        val blurredBmp = LegacyFrostBlur.blurDownscaled(
                            src = androidBmp,
                            maxDim = maxDim,
                            radius = blurRadius,
                            saturation = saturation,
                            scratch = scratch,
                        )
                        if (blurredBmp !== androidBmp && !androidBmp.isRecycled) {
                            androidBmp.recycle()
                        }
                        blurredBmp
                    }
                    if (finalBmp != null && finalBmp.width > 0 && finalBmp.height > 0) {
                        val s = BitmapShader(finalBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        if (finalBmp.width != targetSize.width || finalBmp.height != targetSize.height) {
                            val m = Matrix()
                            m.setScale(
                                targetSize.width.toFloat() / finalBmp.width.toFloat(),
                                targetSize.height.toFloat() / finalBmp.height.toFloat(),
                            )
                            s.setLocalMatrix(m)
                        }
                        s
                    } else {
                        null
                    }
                }
                if (shader != null) {
                    backdrop.staticShaderSize = targetSize
                    backdrop.staticBlurredShader = shader
                    backdrop.staticShaderVersion = targetVersion
                    backdrop.staticShaderRevision++
                    backdrop.staticShaderReadyTick.value = backdrop.staticShaderRevision
                    backdrop.notifyObservers(scheduleDeferred = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep frosted panel fallback if driver rejects readback.
            }
        }
    }
}
