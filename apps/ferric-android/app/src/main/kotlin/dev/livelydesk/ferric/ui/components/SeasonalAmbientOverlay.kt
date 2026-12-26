package dev.livelydesk.ferric.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Resolve automatic seasonal ambient particle effect from calendar month (`1..=12`).
 * Mirrors Rust `ferric_core::theme::resolve_seasonal_ambient`.
 */
fun resolveSeasonalAmbientEffect(month1To12: Int): String = when (month1To12) {
    12, 1, 2 -> "snow"
    3, 4, 5 -> "sakura"
    6, 7, 8 -> "shooting_stars"
    9, 10, 11 -> "autumn_maple"
    else -> "snow"
}

fun currentCalendarMonth1To12(): Int = Calendar.getInstance().get(Calendar.MONTH) + 1

fun effectiveAmbientEffect(setting: String?, month1To12: Int = currentCalendarMonth1To12()): String {
    val clean = setting?.trim().orEmpty()
    return when (clean) {
        "off", "snow", "sakura", "autumn_maple", "shooting_stars", "fireflies", "rain", "bokeh" -> clean
        else -> resolveSeasonalAmbientEffect(month1To12)
    }
}

fun ambientEffectLabel(key: String): String = when (key.trim()) {
    "off" -> "Off"
    "auto" -> "Auto (Season)"
    "snow" -> "Snowfall"
    "sakura" -> "Sakura Petals"
    "autumn_maple" -> "Autumn Maple"
    "shooting_stars" -> "Shooting Stars"
    "fireflies" -> "Fireflies"
    "rain" -> "Gentle Rain"
    "bokeh" -> "Soft Bokeh"
    else -> "Auto (Season)"
}

/**
 * Format the Theme Studio seasonal preview subtitle without passing interpolated `%`
 * through `String.format` (which throws `UnknownFormatConversionException`).
 */
fun formatSeasonalPreviewSubtitle(
    activeAmbLabel: String,
    intensity: Float,
    speed: Float,
): String {
    val pct = (intensity.coerceIn(0f, 1f) * 100f).toInt()
    val spd = String.format(Locale.US, "%.1fx", speed.coerceIn(0.4f, 1.8f))
    return "$activeAmbLabel · $pct% · $spd"
}

private class AmbientParticlePool(capacity: Int, seed: Long) {
    val cap: Int = capacity
    val x = FloatArray(capacity)
    val y = FloatArray(capacity)
    val depth = FloatArray(capacity) // 0.0 (far background) .. 1.0 (crisp foreground)
    val size = FloatArray(capacity)
    val speed = FloatArray(capacity)
    val drift = FloatArray(capacity)
    val phase = FloatArray(capacity)
    val spin = FloatArray(capacity)
    val variant = FloatArray(capacity)

    init {
        val rng = Random(seed)
        for (i in 0 until capacity) {
            val d = rng.nextFloat()
            x[i] = rng.nextFloat()
            y[i] = rng.nextFloat()
            depth[i] = d
            size[i] = 0.55f + d * 0.95f
            speed[i] = 0.45f + d * 0.95f
            drift[i] = -0.45f + rng.nextFloat() * 0.90f
            phase[i] = rng.nextFloat() * (2f * PI.toFloat())
            val dir = if (rng.nextBoolean()) 1f else -1f
            spin[i] = dir * (10f + rng.nextFloat() * 26f)
            variant[i] = rng.nextFloat()
        }
    }
}

private class SeasonalSpriteSet(
    val sprites: List<Bitmap>,
    val secondary: Bitmap? = null,
)

/**
 * Lightweight, click-through seasonal particle overlay mounted OUTSIDE `ferricBackdropSource`
 * so Liquid Glass RenderEffect FBO captures are never invalidated per frame.
 *
 * Uses tiny pre-baked procedural offscreen sprites (crystalline dendritic snowflakes, notched
 * cherry blossom petals, 5-lobed serrated maple leaves, 4-point diffraction stars & chromatic
 * meteor streaks, exponential firefly halos, tapered rain streaks, and optical lens bokeh)
 * blitted with a single reused `Matrix` and `Paint` -> zero per-frame allocations, ~28 fps cap,
 * pauses completely when backgrounded (`!RESUMED`), and halves density under Power Saver.
 */
@Composable
fun SeasonalAmbientOverlay(
    effectSetting: String?,
    intensity: Float,
    speed: Float,
    isLightSurface: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
    maxParticles: Int = Int.MAX_VALUE,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var currentMonth by remember { mutableIntStateOf(currentCalendarMonth1To12()) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, _ ->
            val resumedNow = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            isResumed = resumedNow
            if (resumedNow) {
                currentMonth = currentCalendarMonth1To12()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val resolved = remember(effectSetting, currentMonth) {
        effectiveAmbientEffect(effectSetting, currentMonth)
    }
    val clampedIntensity = intensity.coerceIn(0f, 1f)
    val latestSpeed by rememberUpdatedState(speed.coerceIn(0.4f, 1.8f))
    if (resolved == "off" || clampedIntensity <= 0.01f || !isResumed) return

    val powerSave = remember(isResumed) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
    }

    val baseCapacity = when (resolved) {
        "snow" -> 46
        "rain" -> 52
        "sakura" -> 28
        "autumn_maple" -> 24
        "shooting_stars" -> 36
        "fireflies" -> 24
        "bokeh" -> 16
        else -> 28
    }
    val capacity = baseCapacity.coerceAtMost(maxParticles.coerceAtLeast(6))
    val pool = remember(resolved, capacity) { AmbientParticlePool(capacity, resolved.hashCode().toLong()) }
    val accentArgb = accentColor.toArgb()
    val spriteSet = remember(resolved, isLightSurface, accentArgb) {
        buildSeasonalSpriteSet(resolved, isLightSurface, accentArgb)
    }
    val drawMatrix = remember { Matrix() }
    val drawPaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.FILTER_BITMAP_FLAG)
    }
    val ripplePaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
        }
    }

    val frameTick = remember { mutableLongStateOf(0L) }
    val elapsedState = remember { floatArrayOf(0f) }

    LaunchedEffect(resolved, isResumed, powerSave) {
        var lastNanos = 0L
        var accumNanos = 0L
        val targetStepNanos = if (powerSave) 50_000_000L else 33_000_000L // ~20-30 fps cap
        while (true) {
            withFrameNanos { now ->
                if (lastNanos == 0L) {
                    lastNanos = now
                    return@withFrameNanos
                }
                val dtNanos = (now - lastNanos).coerceIn(0L, 120_000_000L)
                lastNanos = now
                accumNanos += dtNanos
                if (accumNanos >= targetStepNanos) {
                    val dt = (accumNanos / 1_000_000_000f) * latestSpeed
                    accumNanos = 0L
                    elapsedState[0] = (elapsedState[0] + dt) % 6283.18f
                    advancePool(pool, resolved, dt, elapsedState[0])
                    frameTick.longValue++
                }
            }
        }
    }

    val activeCount = if (powerSave) (capacity / 2).coerceAtLeast(6) else capacity

    Canvas(modifier = modifier.fillMaxSize()) {
        // Observe tick strictly inside draw scope -> zero recomposition overhead
        val tick = frameTick.longValue
        if (tick < 0L) return@Canvas
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val t = elapsedState[0]
        when (resolved) {
            "snow" -> drawSnow(pool, activeCount, w, h, t, clampedIntensity, spriteSet, drawMatrix, drawPaint)
            "sakura" -> drawSakura(pool, activeCount, w, h, t, clampedIntensity, spriteSet, drawMatrix, drawPaint)
            "autumn_maple" -> drawMaple(pool, activeCount, w, h, t, clampedIntensity, spriteSet, drawMatrix, drawPaint)
            "shooting_stars" -> drawShootingStars(pool, activeCount, w, h, t, clampedIntensity, spriteSet, drawMatrix, drawPaint)
            "fireflies" -> drawFireflies(pool, activeCount, w, h, t, clampedIntensity, spriteSet, drawMatrix, drawPaint)
            "rain" -> drawRain(pool, activeCount, w, h, t, clampedIntensity, isLightSurface, spriteSet, drawMatrix, drawPaint, ripplePaint)
            "bokeh" -> drawBokeh(pool, activeCount, w, h, t, clampedIntensity, spriteSet, drawMatrix, drawPaint)
        }
    }
}

private fun advancePool(pool: AmbientParticlePool, effect: String, dt: Float, elapsed: Float) {
    val n = pool.cap
    val wind = sin(elapsed * 0.24f) * 0.014f
    for (i in 0 until n) {
        when (effect) {
            "snow" -> {
                val depthFactor = 0.48f + pool.depth[i] * 0.72f
                pool.y[i] += dt * (0.050f * pool.speed[i] * depthFactor)
                pool.x[i] += dt * ((0.012f * pool.drift[i] + wind) * depthFactor)
                if (pool.y[i] > 1.07f) pool.y[i] = -0.07f
                if (pool.x[i] < -0.07f) pool.x[i] = 1.07f
                if (pool.x[i] > 1.07f) pool.x[i] = -0.07f
            }
            "sakura" -> {
                pool.y[i] += dt * (0.056f * pool.speed[i])
                pool.x[i] -= dt * (0.032f * pool.speed[i] - wind * 0.8f)
                if (pool.y[i] > 1.08f) pool.y[i] = -0.08f
                if (pool.x[i] < -0.08f) pool.x[i] = 1.08f
                if (pool.x[i] > 1.08f) pool.x[i] = -0.08f
            }
            "autumn_maple" -> {
                pool.y[i] += dt * (0.048f * pool.speed[i])
                pool.x[i] -= dt * (0.022f * pool.speed[i] - wind)
                if (pool.y[i] > 1.09f) pool.y[i] = -0.09f
                if (pool.x[i] < -0.09f) pool.x[i] = 1.09f
                if (pool.x[i] > 1.09f) pool.x[i] = -0.09f
            }
            "rain" -> {
                val depthFactor = 0.58f + pool.depth[i] * 0.82f
                pool.y[i] += dt * (0.76f * pool.speed[i] * depthFactor)
                pool.x[i] -= dt * (0.16f * pool.speed[i] * depthFactor)
                if (pool.y[i] > 1.12f) {
                    pool.y[i] -= 1.24f
                    pool.x[i] = (pool.x[i] + 1.20f) % 1.0f
                }
            }
            "bokeh" -> {
                pool.y[i] -= dt * (0.015f * pool.speed[i])
                if (pool.y[i] < -0.22f) pool.y[i] = 1.22f
            }
            else -> {
                // shooting_stars & fireflies animate analytically from elapsed time
            }
        }
    }
}

private fun DrawScope.blitSprite(
    bmp: Bitmap,
    cx: Float,
    cy: Float,
    scaleX: Float,
    scaleY: Float,
    rotationDeg: Float,
    alpha: Float,
    matrix: Matrix,
    paint: AndroidPaint,
    skewX: Float = 0f,
) {
    val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    if (a <= 2) return
    val halfW = bmp.width * 0.5f
    val halfH = bmp.height * 0.5f
    matrix.reset()
    matrix.postTranslate(-halfW, -halfH)
    matrix.postScale(scaleX, scaleY)
    if (skewX != 0f) {
        matrix.postSkew(skewX, 0f)
    }
    if (rotationDeg != 0f) {
        matrix.postRotate(rotationDeg)
    }
    matrix.postTranslate(cx, cy)
    paint.alpha = a
    drawContext.canvas.nativeCanvas.drawBitmap(bmp, matrix, paint)
}

private fun DrawScope.drawSnow(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
) {
    val list = sprites.sprites
    if (list.size < 4) return
    for (i in 0 until count) {
        val d = pool.depth[i]
        val swayAmp = (10f + d * 18f) * density * 0.5f
        val sway = sin(t * (0.65f + pool.variant[i] * 0.55f) + pool.phase[i]) * swayAmp
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h

        // Far background flakes (~22%) use soft depth-of-field frost puffs;
        // midground & foreground flakes (~78%) render crisp 6-pointed crystalline snowflakes!
        val bmp = if (d < 0.22f) {
            list[3]
        } else {
            list[(i + (pool.variant[i] * 3f).toInt()) % 3]
        }
        val targetDiameterPx = if (d < 0.22f) {
            (7f + d * 24f) * density
        } else {
            (11.5f + d * 17.5f) * density
        }
        val sc = targetDiameterPx / bmp.width.toFloat()
        val angle = (t * pool.spin[i] + pool.phase[i] * 57.2958f) % 360f
        // Subtle 3D ice-crystal tilt & icy glint
        val tiltY = if (d < 0.22f) 1f else (0.76f + 0.24f * abs(cos(t * 0.7f + pool.phase[i])))
        val glint = 0.78f + 0.22f * sin(t * 2.1f + pool.phase[i] * 2.3f)
        val baseAlpha = if (d < 0.22f) 0.34f + d * 0.6f else 0.48f + d * 0.44f
        val alpha = (baseAlpha * intensity * glint).coerceIn(0f, 0.94f)
        blitSprite(bmp, px, py, sc, sc * tiltY, angle, alpha, matrix, paint)
    }
}

private fun DrawScope.drawSakura(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
) {
    val list = sprites.sprites
    if (list.isEmpty()) return
    for (i in 0 until count) {
        val d = pool.depth[i]
        val sway = sin(t * (0.95f + pool.variant[i] * 0.45f) + pool.phase[i]) * (18f + d * 16f) * density * 0.5f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val bmp = list[i % list.size]
        val targetPx = (13f + d * 15f) * density
        val sc = targetPx / bmp.width.toFloat()
        val tumblePhase = t * (1.25f + pool.variant[i] * 0.65f) + pool.phase[i]
        val flipY = 0.34f + 0.66f * abs(cos(tumblePhase))
        val skewX = 0.18f * sin(tumblePhase)
        val angle = (t * pool.spin[i] * 1.15f + sin(tumblePhase) * 24f + pool.phase[i] * 57.3f) % 360f
        val alpha = ((0.52f + d * 0.40f) * intensity).coerceIn(0f, 0.92f)
        blitSprite(bmp, px, py, sc, sc * flipY, angle, alpha, matrix, paint, skewX = skewX)
    }
}

private fun DrawScope.drawMaple(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
) {
    val list = sprites.sprites
    if (list.isEmpty()) return
    for (i in 0 until count) {
        val d = pool.depth[i]
        val swingPhase = t * (0.90f + pool.variant[i] * 0.40f) + pool.phase[i]
        val sway = sin(swingPhase) * (24f + d * 18f) * density * 0.5f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val bmp = list[i % list.size]
        val targetPx = (17f + d * 19f) * density
        val sc = targetPx / bmp.width.toFloat()
        // Natural pendulum glide with gentle flutter instead of robotic constant spin
        val rockAngle = (pool.phase[i] * 28f + sin(swingPhase) * 38f + t * pool.spin[i] * 0.35f) % 360f
        val flipY = 0.48f + 0.52f * abs(cos(swingPhase * 0.85f))
        val alpha = ((0.56f + d * 0.36f) * intensity).coerceIn(0f, 0.92f)
        blitSprite(bmp, px, py, sc, sc * flipY, rockAngle, alpha, matrix, paint)
    }
}

private fun DrawScope.drawShootingStars(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
) {
    val stars = sprites.sprites
    if (stars.isEmpty()) return
    // Twinkling 4-pointed diffraction constellation field
    for (i in 0 until count) {
        val twWave = 0.5f + 0.5f * sin(t * (1.1f + pool.variant[i] * 2.1f) + pool.phase[i])
        val tw = 0.28f + 0.72f * twWave * twWave
        val bmp = stars[i % stars.size]
        val targetPx = (6.5f + pool.size[i] * 9.5f) * density * (0.78f + 0.26f * tw)
        val sc = targetPx / bmp.width.toFloat()
        val px = pool.x[i] * w
        val py = pool.y[i] * h * 0.84f
        val alpha = (0.68f * tw * intensity).coerceIn(0f, 0.92f)
        blitSprite(bmp, px, py, sc, sc, 0f, alpha, matrix, paint)
    }

    // Dramatic chromatic tapered meteors with glowing 4-point lens flare head
    val meteorBmp = sprites.secondary ?: return
    val meteorAngleDeg = 145f // traveling diagonally down-left
    val dirX = cos(meteorAngleDeg * PI.toFloat() / 180f)
    val dirY = sin(meteorAngleDeg * PI.toFloat() / 180f)
    for (m in 0 until 3) {
        val raw = t * 0.21f + m * 0.37f
        val cycle = raw % 1.0f
        val periodIdx = raw.toInt()
        if (cycle > 0.48f) continue
        val u = cycle / 0.48f
        val fade = sin(u * PI.toFloat()).pow(0.75f).coerceIn(0f, 1f)
        val sx = w * (0.34f + 0.24f * m + ((periodIdx * 13 + m * 7) % 5) * 0.055f)
        val sy = h * (0.04f + 0.14f * m + ((periodIdx * 5 + m * 3) % 4) * 0.04f)
        val travel = w * 0.56f * u
        val hx = sx + dirX * travel
        val hy = sy + dirY * travel
        val meteorLenPx = (95f + m * 28f) * density * (0.65f + 0.45f * fade)
        val scX = meteorLenPx / meteorBmp.width.toFloat()
        val scY = (20f * density) / meteorBmp.height.toFloat()
        // Center bitmap slightly behind head along -dir so head sits right at (hx, hy)
        val cx = hx - dirX * (meteorLenPx * 0.36f)
        val cy = hy - dirY * (meteorLenPx * 0.36f)
        blitSprite(
            bmp = meteorBmp,
            cx = cx,
            cy = cy,
            scaleX = scX,
            scaleY = scY,
            rotationDeg = meteorAngleDeg,
            alpha = (0.95f * fade * intensity).coerceIn(0f, 0.98f),
            matrix = matrix,
            paint = paint,
        )
    }
}

private fun DrawScope.drawFireflies(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
) {
    val list = sprites.sprites
    if (list.isEmpty()) return
    for (i in 0 until count) {
        val d = pool.depth[i]
        val fx = pool.x[i] * w + sin(t * (0.36f + pool.variant[i] * 0.32f) + pool.phase[i]) * (28f + d * 20f) * density * 0.5f
        val fy = pool.y[i] * h + cos(t * (0.29f + pool.speed[i] * 0.24f) + pool.phase[i] * 1.3f) * (22f + d * 18f) * density * 0.5f
        val wave = (0.5f + 0.5f * sin(t * (0.95f + pool.variant[i] * 1.25f) + pool.phase[i]))
        val pulse = wave * wave * wave
        val a = (pulse * intensity * (0.55f + d * 0.45f)).coerceIn(0f, 0.96f)
        if (a < 0.03f) continue
        val bmp = list[i % list.size]
        val targetPx = (16f + d * 18f) * density * (0.80f + 0.32f * wave)
        val sc = targetPx / bmp.width.toFloat()
        blitSprite(bmp, fx, fy, sc, sc, 0f, a, matrix, paint)
    }
}

private fun DrawScope.drawRain(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    isLight: Boolean,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
    ripplePaint: AndroidPaint,
) {
    val bmp = sprites.sprites.firstOrNull() ?: return
    val angleDeg = 12.5f // wind-slanted rain
    for (i in 0 until count) {
        val d = pool.depth[i]
        val px = pool.x[i] * w
        val py = pool.y[i] * h
        val lenPx = (24f + d * 28f) * density
        val widthPx = (2.8f + d * 2.4f) * density
        val scX = widthPx / bmp.width.toFloat()
        val scY = lenPx / bmp.height.toFloat()
        val alpha = ((0.24f + d * 0.46f) * intensity).coerceIn(0f, 0.78f)
        blitSprite(bmp, px, py, scX, scY, angleDeg, alpha, matrix, paint)
    }

    // Subtle expanding splash ripples along the lower mist plane
    val rippleRgb = if (isLight) 0x3E5B85 else 0xCBE4FF
    ripplePaint.strokeWidth = 1.1f * density
    val canvas = drawContext.canvas.nativeCanvas
    for (r in 0 until 5) {
        val raw = t * 0.85f + r * 0.23f
        val life = raw % 1.0f
        if (life > 0.72f) continue
        val u = life / 0.72f
        val seed = raw.toInt() * 31 + r * 17
        val rx = (((seed * 73) and 0xFF) / 255f) * w * 0.88f + w * 0.06f
        val ry = h * (0.86f + (((seed * 29) and 0x3F) / 63f) * 0.11f)
        val radX = (4f + u * 16f) * density
        val radY = radX * 0.28f
        val a = ((1f - u) * (1f - u) * 0.34f * intensity * 255f).roundToInt().coerceIn(0, 255)
        if (a <= 2) continue
        ripplePaint.color = (a shl 24) or rippleRgb
        canvas.drawOval(rx - radX, ry - radY, rx + radX, ry + radY, ripplePaint)
    }
}

private fun DrawScope.drawBokeh(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
) {
    val list = sprites.sprites
    if (list.isEmpty()) return
    for (i in 0 until count) {
        val d = pool.depth[i]
        val driftX = sin(t * (0.16f + pool.variant[i] * 0.12f) + pool.phase[i]) * (22f + d * 24f) * density * 0.5f
        val px = pool.x[i] * w + driftX
        val py = pool.y[i] * h
        val bmp = list[i % list.size]
        val breath = 0.90f + 0.12f * sin(t * 0.55f + pool.phase[i])
        val targetPx = (44f + d * 68f) * density * breath
        val sc = targetPx / bmp.width.toFloat()
        val rot = (pool.phase[i] * 57.3f + t * 3.5f) % 360f
        val shimmer = 0.72f + 0.28f * sin(t * 0.8f + pool.phase[i] * 1.7f)
        val alpha = ((0.30f + d * 0.34f) * intensity * shimmer).coerceIn(0f, 0.72f)
        blitSprite(bmp, px, py, sc, sc, rot, alpha, matrix, paint)
    }
}

// ============================================================================================
// Procedural Sprite Bakery (runs ONCE per effect/theme change, <120 KB total RAM)
// ============================================================================================

private fun argb(alpha: Float, r: Int, g: Int, b: Int): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    return (a shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}

private fun argbWithAlpha(rgb: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    return (a shl 24) or (rgb and 0x00FFFFFF)
}

private fun buildSeasonalSpriteSet(
    effect: String,
    isLight: Boolean,
    accentArgb: Int,
): SeasonalSpriteSet = when (effect) {
    "snow" -> SeasonalSpriteSet(
        listOf(
            bakeSnowflakeDendrite(96, isLight),
            bakeSnowflakeStellarPlate(96, isLight),
            bakeSnowflakeCrystalStar(80, isLight),
            bakeSnowSoftFlurry(64, isLight),
        ),
    )
    "sakura" -> SeasonalSpriteSet(
        listOf(
            bakeSakuraPetal(84, isLight, variant = 0),
            bakeSakuraPetal(84, isLight, variant = 1),
            bakeSakuraPetal(84, isLight, variant = 2),
        ),
    )
    "autumn_maple" -> SeasonalSpriteSet(
        listOf(
            bakeMapleLeaf(96, variant = 0),
            bakeMapleLeaf(96, variant = 1),
            bakeMapleLeaf(96, variant = 2),
        ),
    )
    "shooting_stars" -> SeasonalSpriteSet(
        sprites = listOf(
            bakeDiffractionStar(56, isLight, tint = 0),
            bakeDiffractionStar(56, isLight, tint = 1),
            bakeDiffractionStar(56, isLight, tint = 2),
        ),
        secondary = bakeMeteorStreak(256, 40, isLight),
    )
    "fireflies" -> SeasonalSpriteSet(
        listOf(
            bakeFireflyOrb(72, isLight, warm = true),
            bakeFireflyOrb(72, isLight, warm = false),
        ),
    )
    "rain" -> SeasonalSpriteSet(
        listOf(bakeRainStreak(20, 112, isLight)),
    )
    "bokeh" -> SeasonalSpriteSet(
        listOf(
            bakeOpticalBokeh(128, accentArgb, hexagonal = false),
            bakeOpticalBokeh(128, if (isLight) 0xFF5D7EA8.toInt() else 0xFFFFE9CF.toInt(), hexagonal = true),
            bakeOpticalBokeh(128, if (isLight) 0xFF8C6BB1.toInt() else 0xFFC7E4FF.toInt(), hexagonal = false),
        ),
    )
    else -> SeasonalSpriteSet(emptyList())
}

/** Classic 6-pointed fern dendrite snowflake with two tiers of 60-degree crystal branches & hex hub. */
private fun bakeSnowflakeDendrite(size: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.43f

    // Delicate frosty radial aura behind crystal arms
    val auraPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            r * 1.08f,
            intArrayOf(
                if (isLight) argb(0.24f, 92, 130, 178) else argb(0.30f, 200, 232, 255),
                if (isLight) argb(0.08f, 92, 130, 178) else argb(0.10f, 170, 214, 255),
                0x00000000,
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawCircle(cx, cy, r * 1.08f, auraPaint)

    val iceRim = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
        color = if (isLight) argb(0.50f, 68, 102, 148) else argb(0.52f, 176, 222, 255)
        strokeWidth = size * 0.052f
    }
    val iceCore = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
        color = if (isLight) argb(0.95f, 44, 72, 114) else argb(0.98f, 255, 255, 255)
        strokeWidth = size * 0.028f
    }
    val branchRim = AndroidPaint(iceRim).apply { strokeWidth = size * 0.036f }
    val branchCore = AndroidPaint(iceCore).apply { strokeWidth = size * 0.020f }

    fun drawArms(mainP: AndroidPaint, subP: AndroidPaint) {
        val hexPath = AndroidPath()
        val hexR = r * 0.25f
        for (k in 0 until 6) {
            val a = k * (PI.toFloat() / 3f)
            val hx = cx + cos(a) * hexR
            val hy = cy + sin(a) * hexR
            if (k == 0) hexPath.moveTo(hx, hy) else hexPath.lineTo(hx, hy)
        }
        hexPath.close()
        c.drawPath(hexPath, subP)

        for (k in 0 until 6) {
            c.save()
            c.rotate(k * 60f, cx, cy)
            // Primary crystal spine
            c.drawLine(cx, cy, cx, cy - r * 0.96f, mainP)
            // Tier 1 branches (at 42% radius)
            val y1 = cy - r * 0.42f
            val b1 = r * 0.28f
            c.drawLine(cx, y1, cx - b1 * 0.866f, y1 - b1 * 0.5f, subP)
            c.drawLine(cx, y1, cx + b1 * 0.866f, y1 - b1 * 0.5f, subP)
            // Tier 2 branches (at 70% radius)
            val y2 = cy - r * 0.70f
            val b2 = r * 0.21f
            c.drawLine(cx, y2, cx - b2 * 0.866f, y2 - b2 * 0.5f, subP)
            c.drawLine(cx, y2, cx + b2 * 0.866f, y2 - b2 * 0.5f, subP)
            // Delicate crystal tip V-fork (at 88% radius)
            val y3 = cy - r * 0.87f
            val b3 = r * 0.10f
            c.drawLine(cx, y3, cx - b3 * 0.866f, y3 - b3 * 0.5f, subP)
            c.drawLine(cx, y3, cx + b3 * 0.866f, y3 - b3 * 0.5f, subP)
            c.restore()
        }
    }

    drawArms(iceRim, branchRim)
    drawArms(iceCore, branchCore)

    val centerPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = if (isLight) argb(0.90f, 64, 96, 142) else argb(1f, 255, 255, 255)
    }
    c.drawCircle(cx, cy, size * 0.042f, centerPaint)
    return bmp
}

/** Faceted hexagonal stellar-plate snowflake with crystalline prism core & pointed rays. */
private fun bakeSnowflakeStellarPlate(size: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.42f

    // Translucent faceted hexagonal core plate
    val hexPath = AndroidPath()
    val plateR = r * 0.38f
    for (k in 0 until 6) {
        val a = k * (PI.toFloat() / 3f) - (PI.toFloat() / 2f)
        val px = cx + cos(a) * plateR
        val py = cy + sin(a) * plateR
        if (k == 0) hexPath.moveTo(px, py) else hexPath.lineTo(px, py)
    }
    hexPath.close()

    val fillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            plateR,
            intArrayOf(
                if (isLight) argb(0.45f, 88, 124, 170) else argb(0.68f, 232, 246, 255),
                if (isLight) argb(0.22f, 52, 82, 126) else argb(0.32f, 185, 224, 255),
            ),
            null,
            Shader.TileMode.CLAMP,
        )
    }
    c.drawPath(hexPath, fillPaint)

    val strokePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
        color = if (isLight) argb(0.92f, 48, 78, 120) else argb(0.96f, 246, 252, 255)
        strokeWidth = size * 0.026f
    }
    c.drawPath(hexPath, strokePaint)

    val spearPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
        color = if (isLight) argb(0.88f, 56, 86, 130) else argb(0.94f, 240, 249, 255)
    }
    val spear = AndroidPath()
    for (k in 0 until 6) {
        c.save()
        c.rotate(k * 60f, cx, cy)
        c.drawLine(cx, cy - plateR * 0.55f, cx, cy - r * 0.96f, strokePaint)
        // Diamond crystal spearhead near the tip
        spear.reset()
        spear.moveTo(cx, cy - r * 0.98f)
        spear.lineTo(cx + r * 0.13f, cy - r * 0.72f)
        spear.lineTo(cx, cy - r * 0.54f)
        spear.lineTo(cx - r * 0.13f, cy - r * 0.72f)
        spear.close()
        c.drawPath(spear, spearPaint)
        // Small chevron barb at 55%
        val y1 = cy - r * 0.52f
        c.drawLine(cx, y1, cx - r * 0.16f, y1 - r * 0.10f, strokePaint)
        c.drawLine(cx, y1, cx + r * 0.16f, y1 - r * 0.10f, strokePaint)
        c.restore()
    }
    return bmp
}

/** Crisp delicate 6-point starburst ice crystal with forked tips. */
private fun bakeSnowflakeCrystalStar(size: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.42f

    val glowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            r,
            intArrayOf(
                if (isLight) argb(0.28f, 74, 108, 156) else argb(0.42f, 224, 242, 255),
                0x00000000,
            ),
            null,
            Shader.TileMode.CLAMP,
        )
    }
    c.drawCircle(cx, cy, r, glowPaint)

    val armPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        color = if (isLight) argb(0.95f, 46, 76, 118) else argb(0.98f, 252, 254, 255)
        strokeWidth = size * 0.030f
    }
    val finePaint = AndroidPaint(armPaint).apply { strokeWidth = size * 0.020f }

    for (k in 0 until 6) {
        c.save()
        c.rotate(k * 60f, cx, cy)
        c.drawLine(cx, cy, cx, cy - r * 0.94f, armPaint)
        val yb = cy - r * 0.56f
        c.drawLine(cx, yb, cx - r * 0.22f, yb - r * 0.14f, finePaint)
        c.drawLine(cx, yb, cx + r * 0.22f, yb - r * 0.14f, finePaint)
        c.restore()
    }
    return bmp
}

/** Soft out-of-focus icy frost puff used ONLY for far-background parallax depth. */
private fun bakeSnowSoftFlurry(size: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.46f
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            r,
            intArrayOf(
                if (isLight) argb(0.72f, 84, 118, 166) else argb(0.84f, 244, 250, 255),
                if (isLight) argb(0.32f, 94, 128, 174) else argb(0.36f, 200, 228, 255),
                0x00000000,
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawCircle(cx, cy, r, p)
    return bmp
}

/** Authentic notched Japanese cherry blossom (*somei-yoshino*) petal with watercolor gradient & vein. */
private fun bakeSakuraPetal(size: Int, isLight: Boolean, variant: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.40f

    // Curved cherry blossom petal silhouette with signature top V-notch cleft
    val path = AndroidPath().apply {
        moveTo(cx, cy + r * 0.92f) // tapered petal base
        cubicTo(
            cx + r * 0.72f, cy + r * 0.46f,
            cx + r * 0.88f, cy - r * 0.42f,
            cx + r * 0.24f, cy - r * 0.94f,
        )
        // Signature notched petal cleft at the top edge
        lineTo(cx, cy - r * 0.68f)
        lineTo(cx - r * 0.24f, cy - r * 0.94f)
        cubicTo(
            cx - r * 0.88f, cy - r * 0.42f,
            cx - r * 0.72f, cy + r * 0.46f,
            cx, cy + r * 0.92f,
        )
        close()
    }

    val (baseCol, midCol, tipCol) = when {
        isLight && variant == 0 -> Triple(argb(0.94f, 198, 58, 108), argb(0.90f, 228, 104, 148), argb(0.86f, 248, 172, 198))
        isLight && variant == 1 -> Triple(argb(0.92f, 182, 46, 94), argb(0.88f, 218, 86, 134), argb(0.84f, 242, 154, 186))
        isLight -> Triple(argb(0.90f, 212, 82, 126), argb(0.86f, 236, 132, 168), argb(0.82f, 250, 192, 214))
        variant == 0 -> Triple(argb(0.95f, 255, 136, 180), argb(0.92f, 255, 202, 224), argb(0.90f, 255, 242, 248))
        variant == 1 -> Triple(argb(0.95f, 255, 110, 162), argb(0.92f, 255, 178, 210), argb(0.88f, 255, 228, 240))
        else -> Triple(argb(0.92f, 255, 166, 200), argb(0.90f, 255, 222, 236), argb(0.88f, 255, 248, 252))
    }

    val fillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            cx,
            cy + r * 0.9f,
            cx,
            cy - r * 0.95f,
            intArrayOf(baseCol, midCol, tipCol),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawPath(path, fillPaint)

    // Delicate inner petal vein & soft rim edge
    val veinPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeWidth = size * 0.018f
        color = if (isLight) argb(0.34f, 150, 32, 74) else argb(0.32f, 255, 96, 148)
    }
    c.drawLine(cx, cy + r * 0.74f, cx, cy - r * 0.42f, veinPaint)
    c.drawLine(cx, cy + r * 0.25f, cx + r * 0.24f, cy - r * 0.38f, veinPaint)
    c.drawLine(cx, cy + r * 0.25f, cx - r * 0.24f, cy - r * 0.38f, veinPaint)
    return bmp
}

/** Authentic 5-lobed serrated Japanese maple (*momiji*) leaf with stem, radial autumn tint & venation. */
private fun bakeMapleLeaf(size: Int, variant: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.52f
    val r = size * 0.42f

    // 5-lobed palmate Japanese maple silhouette
    val leaf = AndroidPath().apply {
        moveTo(cx, cy + r * 0.34f)
        // Lower-right lobe
        lineTo(cx + r * 0.56f, cy + r * 0.42f)
        lineTo(cx + r * 0.42f, cy + r * 0.16f)
        // Mid-right serrated lobe
        lineTo(cx + r * 0.94f, cy - r * 0.06f)
        lineTo(cx + r * 0.68f, cy - r * 0.20f)
        lineTo(cx + r * 0.78f, cy - r * 0.34f)
        lineTo(cx + r * 0.36f, cy - r * 0.26f)
        // Center crown serrated lobe
        lineTo(cx + r * 0.28f, cy - r * 0.62f)
        lineTo(cx + r * 0.14f, cy - r * 0.54f)
        lineTo(cx, cy - r * 0.98f)
        lineTo(cx - r * 0.14f, cy - r * 0.54f)
        lineTo(cx - r * 0.28f, cy - r * 0.62f)
        // Mid-left serrated lobe
        lineTo(cx - r * 0.36f, cy - r * 0.26f)
        lineTo(cx - r * 0.78f, cy - r * 0.34f)
        lineTo(cx - r * 0.68f, cy - r * 0.20f)
        lineTo(cx - r * 0.94f, cy - r * 0.06f)
        // Lower-left lobe
        lineTo(cx - r * 0.42f, cy + r * 0.16f)
        lineTo(cx - r * 0.56f, cy + r * 0.42f)
        close()
    }

    val (coreCol, midCol, tipCol) = when (variant) {
        0 -> Triple(argb(0.96f, 255, 206, 84), argb(0.94f, 236, 114, 42), argb(0.92f, 198, 42, 32))
        1 -> Triple(argb(0.96f, 252, 168, 56), argb(0.94f, 224, 72, 38), argb(0.92f, 166, 26, 28))
        else -> Triple(argb(0.96f, 255, 228, 108), argb(0.94f, 242, 158, 44), argb(0.92f, 214, 92, 28))
    }

    val fillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy + r * 0.18f,
            r * 1.05f,
            intArrayOf(coreCol, midCol, tipCol),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawPath(leaf, fillPaint)

    // Delicate curved petiole stem + 5-ray venation
    val veinPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeWidth = size * 0.022f
        color = argb(0.55f, 128, 36, 18)
    }
    val stem = AndroidPath().apply {
        moveTo(cx, cy + r * 0.28f)
        quadTo(cx + r * 0.08f, cy + r * 0.64f, cx + r * 0.18f, cy + r * 0.88f)
    }
    c.drawPath(stem, veinPaint)
    veinPaint.strokeWidth = size * 0.014f
    veinPaint.color = argb(0.38f, 134, 40, 20)
    c.drawLine(cx, cy + r * 0.24f, cx, cy - r * 0.72f, veinPaint)
    c.drawLine(cx, cy + r * 0.22f, cx + r * 0.68f, cy - r * 0.12f, veinPaint)
    c.drawLine(cx, cy + r * 0.22f, cx - r * 0.68f, cy - r * 0.12f, veinPaint)
    c.drawLine(cx, cy + r * 0.26f, cx + r * 0.40f, cy + r * 0.34f, veinPaint)
    c.drawLine(cx, cy + r * 0.26f, cx - r * 0.40f, cy + r * 0.34f, veinPaint)
    return bmp
}

/** 4-pointed diffraction-spike star with luminous pinpoint core. */
private fun bakeDiffractionStar(size: Int, isLight: Boolean, tint: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.46f

    val rgb = when {
        isLight && tint == 0 -> Triple(74, 72, 138)
        isLight && tint == 1 -> Triple(118, 86, 146)
        isLight -> Triple(64, 96, 148)
        tint == 0 -> Triple(246, 250, 255)
        tint == 1 -> Triple(194, 224, 255)
        else -> Triple(255, 236, 198)
    }

    val haloPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            r * 0.65f,
            intArrayOf(
                argb(0.95f, rgb.first, rgb.second, rgb.third),
                argb(0.32f, rgb.first, rgb.second, rgb.third),
                0x00000000,
            ),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawCircle(cx, cy, r * 0.65f, haloPaint)

    // 4-point crisp diamond diffraction spikes
    val spike = AndroidPath().apply {
        val w = r * 0.085f
        moveTo(cx, cy - r)
        lineTo(cx + w, cy - w)
        lineTo(cx + r, cy)
        lineTo(cx + w, cy + w)
        lineTo(cx, cy + r)
        lineTo(cx - w, cy + w)
        lineTo(cx - r, cy)
        lineTo(cx - w, cy - w)
        close()
    }
    val spikePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            r,
            intArrayOf(
                argb(1f, 255, 255, 255),
                argb(0.75f, rgb.first, rgb.second, rgb.third),
                0x00000000,
            ),
            floatArrayOf(0f, 0.32f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawPath(spike, spikePaint)
    return bmp
}

/** Chromatic tapered shooting star sprite oriented along +X (head on the right, fading tail on the left). */
private fun bakeMeteorStreak(w: Int, h: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cy = h * 0.5f
    val headX = w * 0.88f

    // Soft glowing outer plasma tail
    val outerTail = AndroidPath().apply {
        moveTo(w * 0.02f, cy)
        lineTo(headX, cy - h * 0.14f)
        lineTo(headX + h * 0.10f, cy)
        lineTo(headX, cy + h * 0.14f)
        close()
    }
    val outerPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            w * 0.02f,
            cy,
            headX,
            cy,
            intArrayOf(
                0x00000000,
                if (isLight) argb(0.28f, 92, 98, 174) else argb(0.32f, 140, 206, 255),
                if (isLight) argb(0.75f, 70, 74, 146) else argb(0.88f, 238, 248, 255),
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawPath(outerTail, outerPaint)

    // Razor-bright inner core streak
    val coreTail = AndroidPath().apply {
        moveTo(w * 0.16f, cy)
        lineTo(headX, cy - h * 0.055f)
        lineTo(headX + h * 0.05f, cy)
        lineTo(headX, cy + h * 0.055f)
        close()
    }
    val corePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            w * 0.16f,
            cy,
            headX,
            cy,
            intArrayOf(
                0x00000000,
                if (isLight) argb(0.65f, 120, 114, 196) else argb(0.78f, 212, 238, 255),
                argb(1f, 255, 255, 255),
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawPath(coreTail, corePaint)

    // Glowing incandescent head + 4-pointed diamond spark flare
    val headGlow = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            headX,
            cy,
            h * 0.45f,
            intArrayOf(
                argb(1f, 255, 255, 255),
                if (isLight) argb(0.42f, 102, 108, 186) else argb(0.55f, 176, 224, 255),
                0x00000000,
            ),
            floatArrayOf(0f, 0.34f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawCircle(headX, cy, h * 0.45f, headGlow)

    val flareR = h * 0.44f
    val flareW = h * 0.05f
    val flare = AndroidPath().apply {
        moveTo(headX, cy - flareR)
        lineTo(headX + flareW, cy - flareW)
        lineTo(headX + flareR, cy)
        lineTo(headX + flareW, cy + flareW)
        lineTo(headX, cy + flareR)
        lineTo(headX - flareW, cy + flareW)
        lineTo(headX - flareR, cy)
        lineTo(headX - flareW, cy - flareW)
        close()
    }
    val flarePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = argb(0.95f, 255, 255, 255)
    }
    c.drawPath(flare, flarePaint)
    return bmp
}

/** Smooth exponential bioluminescent firefly glow orb (zero hard circle edges). */
private fun bakeFireflyOrb(size: Int, isLight: Boolean, warm: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.48f
    val colors = if (isLight) {
        intArrayOf(
            argb(1f, 255, 248, 200),
            argb(0.85f, 226, 152, 22),
            argb(0.32f, 204, 114, 10),
            0x00000000,
        )
    } else if (warm) {
        intArrayOf(
            argb(1f, 255, 254, 232),
            argb(0.88f, 255, 232, 116),
            argb(0.34f, 255, 174, 38),
            argb(0.08f, 255, 134, 18),
            0x00000000,
        )
    } else {
        intArrayOf(
            argb(1f, 246, 255, 224),
            argb(0.84f, 214, 246, 112),
            argb(0.30f, 160, 218, 56),
            argb(0.06f, 120, 186, 36),
            0x00000000,
        )
    }
    val stops = if (colors.size == 5) {
        floatArrayOf(0f, 0.18f, 0.42f, 0.72f, 1f)
    } else {
        floatArrayOf(0f, 0.22f, 0.55f, 1f)
    }
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(cx, cy, r, colors, stops, Shader.TileMode.CLAMP)
    }
    c.drawCircle(cx, cy, r, p)
    return bmp
}

/** Tapered raindrop streak (transparent mist tail -> gleaming droplet head at bottom). */
private fun bakeRainStreak(w: Int, h: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = w * 0.5f
    val drop = AndroidPath().apply {
        moveTo(cx, h * 0.03f)
        lineTo(cx + w * 0.24f, h * 0.88f)
        quadTo(cx, h * 0.99f, cx - w * 0.24f, h * 0.88f)
        close()
    }
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            cx,
            h * 0.03f,
            cx,
            h * 0.97f,
            intArrayOf(
                0x00000000,
                if (isLight) argb(0.40f, 68, 98, 140) else argb(0.38f, 184, 216, 255),
                if (isLight) argb(0.90f, 48, 76, 118) else argb(0.95f, 238, 247, 255),
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    c.drawPath(drop, p)
    return bmp
}

/** Optical camera-lens bokeh with spherical aberration soft bright rim & feathered falloff. */
private fun bakeOpticalBokeh(size: Int, tintArgb: Int, hexagonal: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.45f
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            r,
            intArrayOf(
                argbWithAlpha(tintArgb, 0.20f),
                argbWithAlpha(tintArgb, 0.24f),
                argbWithAlpha(tintArgb, 0.46f),
                argbWithAlpha(tintArgb, 0.14f),
                0x00000000,
            ),
            floatArrayOf(0f, 0.64f, 0.84f, 0.94f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    if (hexagonal) {
        val hex = AndroidPath()
        val sides = 7
        for (k in 0 until sides) {
            val a = k * (2f * PI.toFloat() / sides) - (PI.toFloat() / 2f)
            val px = cx + cos(a) * r
            val py = cy + sin(a) * r
            if (k == 0) hex.moveTo(px, py) else hex.lineTo(px, py)
        }
        hex.close()
        c.drawPath(hex, p)
    } else {
        c.drawCircle(cx, cy, r, p)
    }
    return bmp
}
