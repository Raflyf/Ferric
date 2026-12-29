package dev.livelydesk.ferric.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.livelydesk.ferric.ui.theme.FerricEaseOut
import dev.livelydesk.ferric.ui.theme.blockUnderlyingTouches
import dev.livelydesk.ferric.ui.theme.resolveUiFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

internal object LaunchSplashTimings {
    const val SETTLE_FRAMES = 2
    const val ENTER_ALPHA_MS = 680
    const val ENTER_SCALE_MS = 920
    const val ICON_OFFSET_MS = 860
    const val ICON_ROTATION_MS = 1080
    const val REEL_SPIN_DEGREES = 420f
    const val REEL_SPIN_MS = 1650
    const val WORD_REVEAL_DELAY_MS = 360L
    const val WORD_REVEAL_MS = 880
    const val TAGLINE_DELAY_MS = 1020L
    const val TAGLINE_MS = 560
    const val MOUNT_CONTENT_AT_MS = 1680L
    const val SHOWCASE_HOLD_MIN_MS = 650L
    const val POST_MOUNT_IDLE_MIN_MS = 340L
    const val EXIT_DISSOLVE_MS = 480
}

internal fun computeSplashCharRevealProgress(
    wordReveal: Float,
    index: Int,
    totalChars: Int,
): Float {
    if (totalChars <= 0) return 1f
    val span = totalChars.toFloat() + 1.2f
    val raw = ((wordReveal * span) - index.toFloat()).coerceIn(0f, 1f)
    val inv = 1f - raw
    return 1f - inv * inv * inv
}

internal fun computePostMountHoldDelayMs(
    mountElapsedMs: Long,
    targetHoldMs: Long = LaunchSplashTimings.SHOWCASE_HOLD_MIN_MS,
    minIdleAfterMountMs: Long = LaunchSplashTimings.POST_MOUNT_IDLE_MIN_MS,
): Long {
    val safeElapsed = mountElapsedMs.coerceAtLeast(0L)
    val remainingToTarget = (targetHoldMs - safeElapsed).coerceAtLeast(0L)
    return maxOf(remainingToTarget, minIdleAfterMountMs)
}

/**
 * Cold launch reveal animation built with authentic Ferric Type-I Cassette copper geometry.
 * Anchors playback to the first settled frame, separates static vector geometry from the spinning
 * reel spokes in `drawWithCache`, reads all `Animatable.value` properties strictly in graphics/draw
 * scopes (zero per-frame recompositions), and stages heavy shell composition only after entrance
 * motion completes (~2.8s total unhurried reveal + smooth dissolve).
 */
@Composable
fun FerricLaunchSplash(
    quickResume: Boolean = false,
    onReadyToMountContent: () -> Unit = {},
    onFinished: () -> Unit,
) {
    val latestOnReadyToMount by rememberUpdatedState(onReadyToMountContent)
    val latestOnFinished by rememberUpdatedState(onFinished)

    val enterScale = remember { Animatable(if (quickResume) 0.84f else 0.76f) }
    val enterAlpha = remember { Animatable(0f) }
    val iconRotation = remember { Animatable(if (quickResume) -14f else -18f) }
    val iconOffsetY = remember { Animatable(if (quickResume) 0.75f else 1f) }
    val reelSpin = remember { Animatable(0f) }
    val wordReveal = remember { Animatable(0f) }
    val taglineAlpha = remember { Animatable(0f) }
    val exitAlpha = remember { Animatable(1f) }
    val exitScale = remember { Animatable(1f) }
    var isExiting by remember { mutableStateOf(false) }

    val reelEasing = remember { CubicBezierEasing(0.16f, 0.0f, 0.20f, 1.0f) }
    val brandLetters = remember { listOf("F", "e", "r", "r", "i", "c") }

    val brandFont = remember { resolveUiFontFamily("DM Sans") }
    val brandLetterStyle = remember(brandFont) {
        TextStyle(
            fontFamily = brandFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 21.sp,
            lineHeight = 27.sp,
            letterSpacing = 1.6.sp,
            color = Color(0xFFF3EEE3).copy(alpha = 0.92f),
        )
    }
    val taglineStyle = remember(brandFont) {
        TextStyle(
            fontFamily = brandFont,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            letterSpacing = 2.8.sp,
            color = Color(0xFFDCC0A1).copy(alpha = 0.56f),
        )
    }

    val ambientBrush = remember {
        Brush.radialGradient(
            colors = listOf(
                Color(0x55D9541E),
                Color(0x18AE7D57),
                Color.Transparent,
            ),
        )
    }

    LaunchedEffect(quickResume) {
        val enterScaleMs = if (quickResume) 480 else LaunchSplashTimings.ENTER_SCALE_MS
        val enterAlphaMs = if (quickResume) 340 else LaunchSplashTimings.ENTER_ALPHA_MS
        val iconRotMs = if (quickResume) 560 else LaunchSplashTimings.ICON_ROTATION_MS
        val iconOffMs = if (quickResume) 440 else LaunchSplashTimings.ICON_OFFSET_MS
        val reelDeg = if (quickResume) 300f else LaunchSplashTimings.REEL_SPIN_DEGREES
        val reelMs = if (quickResume) 880 else LaunchSplashTimings.REEL_SPIN_MS
        val wordDelayMs = if (quickResume) 150L else LaunchSplashTimings.WORD_REVEAL_DELAY_MS
        val wordMs = if (quickResume) 440 else LaunchSplashTimings.WORD_REVEAL_MS
        val tagDelayMs = if (quickResume) 440L else LaunchSplashTimings.TAGLINE_DELAY_MS
        val tagMs = if (quickResume) 280 else LaunchSplashTimings.TAGLINE_MS
        val mountAtMs = if (quickResume) 720L else LaunchSplashTimings.MOUNT_CONTENT_AT_MS
        val holdTargetMs = if (quickResume) 260L else LaunchSplashTimings.SHOWCASE_HOLD_MIN_MS
        val postMountIdleMs = if (quickResume) 180L else LaunchSplashTimings.POST_MOUNT_IDLE_MIN_MS
        val exitMs = if (quickResume) 360 else LaunchSplashTimings.EXIT_DISSOLVE_MS

        repeat(LaunchSplashTimings.SETTLE_FRAMES) { withFrameNanos {} }

        launch {
            enterScale.animateTo(
                1f,
                tween(durationMillis = enterScaleMs, easing = FerricEaseOut),
            )
        }
        launch {
            enterAlpha.animateTo(
                1f,
                tween(durationMillis = enterAlphaMs, easing = FerricEaseOut),
            )
        }
        launch {
            iconRotation.animateTo(
                -6f,
                tween(durationMillis = iconRotMs, easing = FerricEaseOut),
            )
        }
        launch {
            iconOffsetY.animateTo(
                0f,
                tween(durationMillis = iconOffMs, easing = FerricEaseOut),
            )
        }
        launch {
            reelSpin.animateTo(
                reelDeg,
                tween(durationMillis = reelMs, easing = reelEasing),
            )
        }
        launch {
            delay(wordDelayMs)
            wordReveal.animateTo(
                1f,
                tween(durationMillis = wordMs, easing = LinearEasing),
            )
        }
        launch {
            delay(tagDelayMs)
            taglineAlpha.animateTo(
                1f,
                tween(durationMillis = tagMs, easing = FerricEaseOut),
            )
        }

        delay(mountAtMs)

        val mountStartNanos = withFrameNanos { it }
        latestOnReadyToMount()
        repeat(3) { withFrameNanos {} }
        val mountEndNanos = withFrameNanos { it }
        val mountElapsedMs = ((mountEndNanos - mountStartNanos) / 1_000_000L).coerceAtLeast(0L)
        delay(computePostMountHoldDelayMs(mountElapsedMs, targetHoldMs = holdTargetMs, minIdleAfterMountMs = postMountIdleMs))

        isExiting = true
        launch {
            exitScale.animateTo(
                1.05f,
                tween(durationMillis = exitMs, easing = FerricEaseOut),
            )
        }
        exitAlpha.animateTo(
            0f,
            tween(durationMillis = exitMs, easing = FerricEaseOut),
        )
        latestOnFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (!isExiting) Modifier.blockUnderlyingTouches() else Modifier)
            .graphicsLayer {
                alpha = exitAlpha.value
                scaleX = exitScale.value
                scaleY = exitScale.value
            }
            .background(Color(0xFF08090D)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(240.dp)
                .graphicsLayer {
                    alpha = enterAlpha.value * 0.90f
                    val s = 0.85f + 0.15f * enterScale.value
                    scaleX = s
                    scaleY = s
                }
                .background(ambientBrush),
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(116.dp)
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                        alpha = enterAlpha.value
                        scaleX = enterScale.value
                        scaleY = enterScale.value
                        rotationZ = iconRotation.value
                        translationY = iconOffsetY.value * 24.dp.toPx()
                    },
            ) {
                // Layer A: Static Type-I cassette body cached across every frame
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val u = size.minDimension / 100f
                            val bodyW = 90f * u
                            val bodyH = 60f * u
                            val bodyLeft = (size.width - bodyW) * 0.5f
                            val bodyTop = (size.height - bodyH) * 0.5f
                            val bodyTopLeft = Offset(bodyLeft, bodyTop)
                            val bodySize = Size(bodyW, bodyH)
                            val bodyCorner = CornerRadius(9f * u, 9f * u)

                            val shellBrush = Brush.linearGradient(
                                listOf(Color(0xFF443B35), Color(0xFF1A1614), Color(0xFF0D0C0C)),
                                start = bodyTopLeft,
                                end = Offset(bodyLeft + bodyW, bodyTop + bodyH),
                            )
                            val bevelBrush = Brush.linearGradient(
                                listOf(
                                    Color(0xFFFFF1D1).copy(alpha = 0.90f),
                                    Color(0xFFAE7D57).copy(alpha = 0.50f),
                                    Color(0xFFD9541E).copy(alpha = 0.92f),
                                ),
                                start = bodyTopLeft,
                                end = Offset(bodyLeft + bodyW, bodyTop + bodyH),
                            )
                            val bevelStroke = Stroke(width = 1.6f * u)

                            val lblLeft = bodyLeft + 6.5f * u
                            val lblTop = bodyTop + 6f * u
                            val lblW = bodyW - 13f * u
                            val lblTopLeft = Offset(lblLeft, lblTop)
                            val lblSize = Size(lblW, 13.5f * u)
                            val lblCorner = CornerRadius(4.5f * u, 4.5f * u)
                            val lblBrush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color(0xFF3A2016),
                                    Color(0xFFBA441B),
                                    Color(0xFFF6B570),
                                ),
                                startX = lblLeft,
                                endX = lblLeft + lblW,
                            )

                            val wavePath = Path().apply {
                                moveTo(lblLeft + 1f * u, lblTop + 9f * u)
                                cubicTo(
                                    lblLeft + lblW * 0.30f,
                                    lblTop + 2f * u,
                                    lblLeft + lblW * 0.65f,
                                    lblTop + 12f * u,
                                    lblLeft + lblW - 1f * u,
                                    lblTop + 5.5f * u,
                                )
                            }
                            val waveColor = Color(0xFFFFF1D1)
                            val waveStroke = Stroke(width = 2.4f * u, cap = StrokeCap.Round)

                            val winLeft = bodyLeft + 11f * u
                            val winTop = bodyTop + 22f * u
                            val winW = bodyW - 22f * u
                            val winH = 20f * u
                            val winTopLeft = Offset(winLeft, winTop)
                            val winSize = Size(winW, winH)
                            val winCorner = CornerRadius(winH * 0.5f, winH * 0.5f)
                            val winBgColor = Color(0xFF0A0908)
                            val winBorderColor = Color(0xFFDCC0A1).copy(alpha = 0.55f)
                            val winBorderStroke = Stroke(width = 1.0f * u)

                            val cy = winTop + winH * 0.5f
                            val leftCx = winLeft + 14.5f * u
                            val rightCx = winLeft + winW - 14.5f * u
                            val leftCenter = Offset(leftCx, cy)
                            val rightCenter = Offset(rightCx, cy)
                            val reelR = 6.2f * u
                            val haloR = reelR * 1.9f
                            val haloColors = listOf(Color(0xFFF6B570), Color(0xFFD9541E), Color(0x00D9541E))
                            val leftHaloBrush = Brush.radialGradient(
                                colors = haloColors,
                                center = leftCenter,
                                radius = haloR,
                            )
                            val rightHaloBrush = Brush.radialGradient(
                                colors = haloColors,
                                center = rightCenter,
                                radius = haloR,
                            )
                            val reelFillColor = Color(0xFF171412)
                            val reelRimColor = Color(0xFFF3EEE3)
                            val reelRimStroke = Stroke(width = 1.3f * u)

                            val brW = 46f * u
                            val brLeft = (size.width - brW) * 0.5f
                            val brTop = bodyTop + bodyH - 13f * u
                            val orangeAccentColor = Color(0xFFD9541E)
                            val accentTopLeft = Offset(size.width * 0.5f - 8.5f * u, brTop + 4.5f * u)
                            val accentSize = Size(17f * u, 3.6f * u)
                            val accentCorner = CornerRadius(1.8f * u, 1.8f * u)
                            val leftPinCenter = Offset(brLeft + 10f * u, brTop + 6.3f * u)
                            val rightPinCenter = Offset(brLeft + brW - 10f * u, brTop + 6.3f * u)
                            val pinR = 2.2f * u
                            val pinStroke = Stroke(width = 1.0f * u)

                            onDrawBehind {
                                drawRoundRect(
                                    brush = shellBrush,
                                    topLeft = bodyTopLeft,
                                    size = bodySize,
                                    cornerRadius = bodyCorner,
                                )
                                drawRoundRect(
                                    brush = bevelBrush,
                                    topLeft = bodyTopLeft,
                                    size = bodySize,
                                    cornerRadius = bodyCorner,
                                    style = bevelStroke,
                                )
                                drawRoundRect(
                                    brush = lblBrush,
                                    topLeft = lblTopLeft,
                                    size = lblSize,
                                    cornerRadius = lblCorner,
                                )
                                drawPath(
                                    path = wavePath,
                                    color = waveColor,
                                    style = waveStroke,
                                )
                                drawRoundRect(
                                    color = winBgColor,
                                    topLeft = winTopLeft,
                                    size = winSize,
                                    cornerRadius = winCorner,
                                )
                                drawRoundRect(
                                    color = winBorderColor,
                                    topLeft = winTopLeft,
                                    size = winSize,
                                    cornerRadius = winCorner,
                                    style = winBorderStroke,
                                )

                                drawCircle(brush = leftHaloBrush, center = leftCenter, radius = haloR)
                                drawCircle(color = reelFillColor, center = leftCenter, radius = reelR)
                                drawCircle(color = reelRimColor, center = leftCenter, radius = reelR, style = reelRimStroke)

                                drawCircle(brush = rightHaloBrush, center = rightCenter, radius = haloR)
                                drawCircle(color = reelFillColor, center = rightCenter, radius = reelR)
                                drawCircle(color = reelRimColor, center = rightCenter, radius = reelR, style = reelRimStroke)

                                drawRoundRect(
                                    color = orangeAccentColor,
                                    topLeft = accentTopLeft,
                                    size = accentSize,
                                    cornerRadius = accentCorner,
                                )
                                drawCircle(color = reelRimColor, center = leftPinCenter, radius = pinR, style = pinStroke)
                                drawCircle(color = reelRimColor, center = rightPinCenter, radius = pinR, style = pinStroke)
                            }
                        },
                )

                // Layer B: Rotating tape reel spokes only (zero per-frame allocations)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val u = size.minDimension / 100f
                            val bodyW = 90f * u
                            val bodyH = 60f * u
                            val bodyLeft = (size.width - bodyW) * 0.5f
                            val bodyTop = (size.height - bodyH) * 0.5f
                            val winLeft = bodyLeft + 11f * u
                            val winTop = bodyTop + 22f * u
                            val winW = bodyW - 22f * u
                            val winH = 20f * u
                            val cy = winTop + winH * 0.5f
                            val leftCx = winLeft + 14.5f * u
                            val rightCx = winLeft + winW - 14.5f * u
                            val leftCenter = Offset(leftCx, cy)
                            val rightCenter = Offset(rightCx, cy)
                            val reelR = 6.2f * u
                            val spokeWidth = 1.2f * u
                            val spokeColor = Color(0xFFF3EEE3)

                            val leftStarts = Array(6) { Offset.Zero }
                            val leftEnds = Array(6) { Offset.Zero }
                            val rightStarts = Array(6) { Offset.Zero }
                            val rightEnds = Array(6) { Offset.Zero }
                            for (k in 0 until 6) {
                                val angle = Math.toRadians(k * 60.0)
                                val dx1 = (cos(angle) * reelR * 0.55f).toFloat()
                                val dy1 = (sin(angle) * reelR * 0.55f).toFloat()
                                val dx2 = (cos(angle) * reelR * 0.96f).toFloat()
                                val dy2 = (sin(angle) * reelR * 0.96f).toFloat()
                                leftStarts[k] = Offset(leftCx + dx1, cy + dy1)
                                leftEnds[k] = Offset(leftCx + dx2, cy + dy2)
                                rightStarts[k] = Offset(rightCx + dx1, cy + dy1)
                                rightEnds[k] = Offset(rightCx + dx2, cy + dy2)
                            }

                            onDrawBehind {
                                val deg = reelSpin.value
                                rotate(degrees = deg, pivot = leftCenter) {
                                    for (k in 0 until 6) {
                                        drawLine(
                                            color = spokeColor,
                                            start = leftStarts[k],
                                            end = leftEnds[k],
                                            strokeWidth = spokeWidth,
                                            cap = StrokeCap.Round,
                                        )
                                    }
                                }
                                rotate(degrees = deg, pivot = rightCenter) {
                                    for (k in 0 until 6) {
                                        drawLine(
                                            color = spokeColor,
                                            start = rightStarts[k],
                                            end = rightEnds[k],
                                            strokeWidth = spokeWidth,
                                            cap = StrokeCap.Round,
                                        )
                                    }
                                }
                            }
                        },
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val totalChars = brandLetters.size
                brandLetters.forEachIndexed { idx, ch ->
                    BasicText(
                        text = ch,
                        style = brandLetterStyle,
                        modifier = Modifier.graphicsLayer {
                            val charProgress = computeSplashCharRevealProgress(
                                wordReveal = wordReveal.value,
                                index = idx,
                                totalChars = totalChars,
                            )
                            alpha = charProgress
                            translationY = (1f - charProgress) * 16.dp.toPx()
                            val s = 0.88f + 0.12f * charProgress
                            scaleX = s
                            scaleY = s
                        },
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            BasicText(
                text = "PURE AUDIO",
                style = taglineStyle,
                modifier = Modifier.graphicsLayer {
                    val t = taglineAlpha.value
                    alpha = t
                    translationY = (1f - t) * 8.dp.toPx()
                },
            )
        }
    }
}
