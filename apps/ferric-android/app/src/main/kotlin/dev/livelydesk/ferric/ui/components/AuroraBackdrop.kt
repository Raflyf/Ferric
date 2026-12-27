package dev.livelydesk.ferric.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onSizeChanged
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
