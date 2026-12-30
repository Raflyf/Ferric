package dev.livelydesk.ferric.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Precision
import java.io.File
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.livelydesk.ferric.ui.theme.CoverShadeColors
import dev.livelydesk.ferric.ui.theme.FerricEaseOut
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Battery-safe Aurora ambient backdrop driven by [CoverShadeColors].
 * Reads animation phase strictly inside Canvas draw scope (zero per-frame recomposition) and
 * freezes cleanly when paused or when the Activity leaves `RESUMED`.
 */
@Composable
fun AuroraBackdrop(
    colors: CoverShadeColors,
    baseCanvas: Color,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    intensity: Float = 0.65f,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val animate = isPlaying && isResumed && intensity > 0.01f
    val phaseState = remember { mutableFloatStateOf(0.6f) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos == 0L) {
                    lastNanos = now
                    return@withFrameNanos
                }
                val dtNanos = now - lastNanos
                if (dtNanos >= 32_000_000L) {
                    lastNanos = now
                    val dt = (dtNanos / 1_000_000_000f).coerceIn(0.001f, 0.12f)
                    phaseState.floatValue = ((phaseState.floatValue + dt * 0.32f) % (2.0 * PI)).toFloat()
                }
            }
        }
    }
    val auroraSpec = remember { tween<Color>(durationMillis = 520, easing = FerricEaseOut) }
    val animCanvas by animateColorAsState(baseCanvas, auroraSpec, label = "aurora_canvas")
    if (intensity <= 0.01f) {
        Canvas(modifier = modifier.fillMaxSize()) { drawRect(animCanvas) }
        return
    }

    val animOrb1 by animateColorAsState(colors.orb1, auroraSpec, label = "aurora_orb1")
    val animOrb2 by animateColorAsState(colors.orb2, auroraSpec, label = "aurora_orb2")
    val animOrb3 by animateColorAsState(colors.orb3, auroraSpec, label = "aurora_orb3")

    var canvasRadius by remember { mutableFloatStateOf(720f) }
    val orb1Brush = remember(animOrb1, intensity, canvasRadius) {
        Brush.radialGradient(
            colors = listOf(animOrb1.copy(alpha = 0.50f * intensity), Color.Transparent),
            center = Offset.Zero,
            radius = canvasRadius,
        )
    }
    val orb2Brush = remember(animOrb2, intensity, canvasRadius) {
        Brush.radialGradient(
            colors = listOf(animOrb2.copy(alpha = 0.42f * intensity), Color.Transparent),
            center = Offset.Zero,
            radius = canvasRadius,
        )
    }
    val orb3Brush = remember(animOrb3, intensity, canvasRadius) {
        val r3 = (canvasRadius * 0.85f).coerceAtLeast(1f)
        Brush.radialGradient(
            colors = listOf(animOrb3.copy(alpha = 0.30f * intensity), Color.Transparent),
            center = Offset.Zero,
            radius = r3,
        )
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged {
                val r = maxOf(it.width, it.height) * 0.72f
                if (r > 16f && kotlin.math.abs(r - canvasRadius) > 24f) {
                    canvasRadius = r
                }
            },
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        // Draw gradients directly at full 1:1 canvas bounds so parent RenderEffect backdrop captures
        // never clip against a downscaled offscreen layer on right/center Liquid Glass pills.
        drawAuroraGradients(
            width = w,
            height = h,
            baseCanvas = animCanvas,
            canvasRadius = canvasRadius,
            phase = phaseState.floatValue,
            orb1Brush = orb1Brush,
            orb2Brush = orb2Brush,
            orb3Brush = orb3Brush,
        )
    }
}

private fun DrawScope.drawAuroraGradients(
    width: Float,
    height: Float,
    baseCanvas: Color,
    canvasRadius: Float,
    phase: Float,
    orb1Brush: Brush,
    orb2Brush: Brush,
    orb3Brush: Brush,
) {
    drawRect(baseCanvas)
    val c1x = width * (0.28f + 0.14f * cos(phase))
    val c1y = height * (0.18f + 0.10f * sin(phase))
    val c2x = width * (0.78f + 0.12f * sin(phase * 0.8f))
    val c2y = height * (0.56f + 0.12f * cos(phase * 0.9f))
    val c3x = width * (0.44f + 0.15f * cos(phase * 1.1f + 1.4f))
    val c3y = height * (0.84f + 0.08f * sin(phase * 0.7f))

    translate(left = c1x, top = c1y) {
        drawCircle(brush = orb1Brush, radius = canvasRadius, center = Offset.Zero)
    }
    translate(left = c2x, top = c2y) {
        drawCircle(brush = orb2Brush, radius = canvasRadius, center = Offset.Zero)
    }
    translate(left = c3x, top = c3y) {
        drawCircle(brush = orb3Brush, radius = canvasRadius * 0.85f, center = Offset.Zero)
    }
}

/**
 * Memory-efficient user custom background photo renderer shared across MainShell, SocialSheet,
 * and ThemeStudio framing previews. Applies GPU-only scale + clamped pan (zero black letterbox
 * gaps at any photo aspect ratio), optional blur, and contrast-preserving dim scrim.
 */
@Composable
fun FerricCustomPhotoBackdrop(
    imagePath: String,
    dim: Float,
    blur: Float,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    isLight: Boolean,
    modifier: Modifier = Modifier,
    maxBlurDp: Float = 22f,
    thumbnailMode: Boolean = false,
    onLoaded: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var imgAspect by remember(imagePath) { mutableFloatStateOf(0f) }
    val legacyBlurStep = if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S && blur > 0.02f) {
        (blur * 6f).toInt().coerceIn(1, 6)
    } else {
        0
    }
    val zoom = scale.coerceIn(0.5f, 3.0f)
    val offX = offsetX.coerceIn(-1.0f, 1.0f)
    val offY = offsetY.coerceIn(-1.0f, 1.0f)
    val density = LocalDensity.current

    // Distinct memoryCacheKey per tier guarantees Theme Studio thumbnails and 240px zoomed-out
    // ambient fills can NEVER overwrite or downgrade the full-resolution wallpaper in Coil's cache.
    val request = remember(context, imagePath, legacyBlurStep, thumbnailMode) {
        val decodeSize = if (thumbnailMode) {
            coil3.size.Size(420, 760)
        } else {
            coil3.size.Size(2560, 2560)
        }
        val cacheKey = if (thumbnailMode) {
            "custom_bg_thumb:$imagePath:$legacyBlurStep"
        } else {
            "custom_bg_full:$imagePath:$legacyBlurStep"
        }
        ImageRequest.Builder(context)
            .data(File(imagePath))
            .memoryCacheKey(cacheKey)
            .size(decodeSize)
            .precision(Precision.INEXACT)
            .apply {
                if (legacyBlurStep > 0) {
                    transformations(
                        dev.livelydesk.ferric.ui.theme.LegacyBlurTransformation(
                            radius = (legacyBlurStep * 3).coerceIn(3, 18),
                            saturation = 1.0f,
                            maxDim = if (thumbnailMode) 320 else 540,
                        ),
                    )
                }
            }
            .build()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { boxSize = it },
        contentAlignment = Alignment.Center,
    ) {
        val hasGeometry = boxSize.width > 0 && boxSize.height > 0 && imgAspect > 0.05f
        if (hasGeometry && zoom < 0.995f) {
            // Soft blurred ambient fill uses a tiny 240px decode under its own isolated cache key.
            val isPreApi31 = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S
            val ambientFillReq = remember(context, imagePath, isPreApi31) {
                ImageRequest.Builder(context)
                    .data(File(imagePath))
                    .memoryCacheKey("custom_bg_ambient:$imagePath:$isPreApi31")
                    .size(coil3.size.Size(240, 240))
                    .precision(Precision.INEXACT)
                    .apply {
                        if (isPreApi31) {
                            transformations(
                                dev.livelydesk.ferric.ui.theme.LegacyBlurTransformation(
                                    radius = 8,
                                    saturation = 1.0f,
                                    maxDim = 180,
                                ),
                            )
                        }
                    }
                    .build()
            }
            AsyncImage(
                model = ambientFillReq,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(26.dp),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f)),
            )
        }
        val bw = boxSize.width.toFloat().coerceAtLeast(1f)
        val bh = boxSize.height.toFloat().coerceAtLeast(1f)
        val boxAsp = bw / bh
        val asp = if (imgAspect > 0.05f) imgAspect else boxAsp
        val coverW = if (asp > boxAsp) bh * asp else bw
        val coverH = if (asp > boxAsp) bh else bw / asp
        val scaledW = coverW * zoom
        val scaledH = coverH * zoom
        val maxPanX = abs(scaledW - bw) * 0.5f
        val maxPanY = abs(scaledH - bh) * 0.5f
        val imgModifier = if (hasGeometry) {
            Modifier
                .requiredSize(
                    width = with(density) { scaledW.toDp() },
                    height = with(density) { scaledH.toDp() },
                )
                .graphicsLayer {
                    translationX = offX * maxPanX
                    translationY = offY * maxPanY
                }
        } else {
            Modifier.fillMaxSize()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = if (hasGeometry) ContentScale.FillBounds else ContentScale.Crop,
            onSuccess = { res ->
                val iw = res.result.image.width
                val ih = res.result.image.height
                if (iw > 0 && ih > 0) {
                    imgAspect = iw.toFloat() / ih.toFloat()
                }
                onLoaded?.invoke()
            },
            modifier = imgModifier
                .then(if (blur > 0.01f) Modifier.blur((blur * maxBlurDp).dp) else Modifier),
        )
        val scrimBase = if (isLight) Color.White else Color.Black
        val scrimAlpha = if (isLight) {
            (dim * 0.82f).coerceIn(0f, 0.85f)
        } else {
            dim.coerceIn(0f, 0.85f)
        }
        if (scrimAlpha > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimBase.copy(alpha = scrimAlpha)),
            )
        }
    }
}
