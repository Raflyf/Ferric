package dev.livelydesk.ferric.ui.components

import android.animation.ValueAnimator
import android.content.Context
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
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

private class AmbientParticlePool(capacity: Int, seed: Long) {
    val cap: Int = capacity
    val x = FloatArray(capacity)
    val y = FloatArray(capacity)
    val size = FloatArray(capacity)
    val speed = FloatArray(capacity)
    val drift = FloatArray(capacity)
    val phase = FloatArray(capacity)
    val variant = FloatArray(capacity)

    init {
        val rng = Random(seed)
        for (i in 0 until capacity) {
            x[i] = rng.nextFloat()
            y[i] = rng.nextFloat()
            size[i] = 0.5f + rng.nextFloat() * 0.9f
            speed[i] = 0.65f + rng.nextFloat() * 0.85f
            drift[i] = -0.35f + rng.nextFloat() * 0.7f
            phase[i] = rng.nextFloat() * (2f * PI.toFloat())
            variant[i] = rng.nextFloat()
        }
    }
}

/**
 * Lightweight, click-through seasonal particle overlay mounted OUTSIDE `ferricBackdropSource`
 * so Liquid Glass RenderEffect FBO captures are never invalidated per frame.
 * Zero per-frame heap allocations, zero recompositions, ~28 fps frame throttle,
 * respects `RESUMED`, reduced motion, and Power Saver mode.
 */
@Composable
fun SeasonalAmbientOverlay(
    effectSetting: String?,
    intensity: Float,
    speed: Float,
    isLightSurface: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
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
    if (resolved == "off" || clampedIntensity <= 0.01f) return

    val animatorsEnabled = remember(isResumed) {
        runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)
    }
    val powerSave = remember(isResumed) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
    }
    if (!isResumed || !animatorsEnabled) return

    val capacity = when (resolved) {
        "snow", "rain" -> 42
        "sakura", "autumn_maple" -> 22
        "shooting_stars" -> 28
        "fireflies" -> 20
        "bokeh" -> 12
        else -> 24
    }
    val pool = remember(resolved, capacity) { AmbientParticlePool(capacity, resolved.hashCode().toLong()) }
    val petalPath = remember { Path() }
    val maplePath = remember {
        Path().apply {
            moveTo(0f, -1f)
            lineTo(0.28f, -0.45f)
            lineTo(0.88f, -0.58f)
            lineTo(0.55f, 0.02f)
            lineTo(0.95f, 0.35f)
            lineTo(0.32f, 0.42f)
            lineTo(0.08f, 0.95f)
            lineTo(-0.08f, 0.95f)
            lineTo(-0.32f, 0.42f)
            lineTo(-0.95f, 0.35f)
            lineTo(-0.55f, 0.02f)
            lineTo(-0.88f, -0.58f)
            lineTo(-0.28f, -0.45f)
            close()
        }
    }
    val frameTick = remember { mutableLongStateOf(0L) }
    val elapsedState = remember { floatArrayOf(0f) }

    LaunchedEffect(resolved, isResumed, animatorsEnabled) {
        var lastNanos = 0L
        var accumNanos = 0L
        val targetStepNanos = 35_000_000L // ~28 fps cap for cool battery & zero jank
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
                    advancePool(pool, resolved, dt)
                    frameTick.longValue++
                }
            }
        }
    }

    val activeCount = if (powerSave) (capacity / 2).coerceAtLeast(4) else capacity

    Canvas(modifier = modifier.fillMaxSize()) {
        // Observe tick strictly inside draw scope -> zero recomposition overhead
        val tick = frameTick.longValue
        if (tick < 0L) return@Canvas
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val t = elapsedState[0]
        when (resolved) {
            "snow" -> drawSnow(pool, activeCount, w, h, t, clampedIntensity, isLightSurface)
            "sakura" -> drawSakura(pool, activeCount, w, h, t, clampedIntensity, isLightSurface, petalPath)
            "autumn_maple" -> drawMaple(pool, activeCount, w, h, t, clampedIntensity, maplePath)
            "shooting_stars" -> drawShootingStars(pool, activeCount, w, h, t, clampedIntensity, isLightSurface)
            "fireflies" -> drawFireflies(pool, activeCount, w, h, t, clampedIntensity, isLightSurface)
            "rain" -> drawRain(pool, activeCount, w, h, clampedIntensity, isLightSurface)
            "bokeh" -> drawBokeh(pool, activeCount, w, h, t, clampedIntensity, accentColor)
        }
    }
}

private fun advancePool(pool: AmbientParticlePool, effect: String, dt: Float) {
    val n = pool.cap
    for (i in 0 until n) {
        when (effect) {
            "snow" -> {
                pool.y[i] += dt * (0.048f * pool.speed[i])
                pool.x[i] += dt * (0.012f * pool.drift[i])
                if (pool.y[i] > 1.04f) pool.y[i] = -0.04f
                if (pool.x[i] < -0.04f) pool.x[i] = 1.04f
                if (pool.x[i] > 1.04f) pool.x[i] = -0.04f
            }
            "sakura", "autumn_maple" -> {
                pool.y[i] += dt * (0.055f * pool.speed[i])
                pool.x[i] -= dt * (0.024f * pool.speed[i])
                if (pool.y[i] > 1.06f) pool.y[i] = -0.06f
                if (pool.x[i] < -0.06f) pool.x[i] = 1.06f
            }
            "rain" -> {
                pool.y[i] += dt * (0.62f * pool.speed[i])
                pool.x[i] -= dt * (0.14f * pool.speed[i])
                if (pool.y[i] > 1.08f) {
                    pool.y[i] -= 1.16f
                    pool.x[i] = (pool.x[i] + 1.18f) % 1.0f
                }
            }
            "bokeh" -> {
                pool.y[i] -= dt * (0.014f * pool.speed[i])
                if (pool.y[i] < -0.18f) pool.y[i] = 1.18f
            }
            else -> {
                // shooting_stars & fireflies animate analytically from elapsed time
            }
        }
    }
}

private fun DrawScope.drawSnow(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    isLight: Boolean,
) {
    val base = if (isLight) Color(0xFF5A7396) else Color(0xFFF0F6FF)
    for (i in 0 until count) {
        val sway = sin(t * (0.7f + pool.variant[i] * 0.6f) + pool.phase[i]) * 14f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val r = (1.6f + pool.size[i] * 2.8f) * density * 0.55f
        val a = (0.18f + 0.34f * pool.variant[i]) * intensity
        drawCircle(color = base.copy(alpha = a), radius = r, center = Offset(px, py))
    }
}

private fun DrawScope.drawSakura(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    isLight: Boolean,
    path: Path,
) {
    val c1 = if (isLight) Color(0xFFD66A8E) else Color(0xFFFFC2D6)
    val c2 = if (isLight) Color(0xFFC24C74) else Color(0xFFFF9EC0)
    for (i in 0 until count) {
        val sway = sin(t * 0.9f + pool.phase[i]) * 20f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val r = (3.8f + pool.size[i] * 4.4f) * density * 0.55f
        val angle = (t * (28f + pool.variant[i] * 40f) + pool.phase[i] * 57f) % 360f
        val tumble = (0.45f + 0.55f * kotlin.math.abs(sin(t * 1.2f + pool.phase[i])))
        val col = if (pool.variant[i] > 0.5f) c1 else c2
        path.reset()
        path.moveTo(0f, -r)
        path.cubicTo(r * 0.95f * tumble, -r * 0.6f, r * 0.85f * tumble, r * 0.55f, 0f, r)
        path.cubicTo(-r * 0.85f * tumble, r * 0.55f, -r * 0.95f * tumble, -r * 0.6f, 0f, -r)
        path.close()
        translate(left = px, top = py) {
            rotate(degrees = angle, pivot = Offset.Zero) {
                drawPath(path = path, color = col.copy(alpha = 0.42f * intensity))
            }
        }
    }
}

private fun DrawScope.drawMaple(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    mapleTemplate: Path,
) {
    val gold = Color(0xFFF2B03E)
    val amber = Color(0xFFE86A2C)
    val crimson = Color(0xFFC93B2B)
    for (i in 0 until count) {
        val sway = sin(t * 0.85f + pool.phase[i]) * 24f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val s = (4.8f + pool.size[i] * 4.6f) * density * 0.55f
        val angle = (t * (22f + pool.variant[i] * 35f) + pool.phase[i] * 57f) % 360f
        val col = when {
            pool.variant[i] < 0.33f -> gold
            pool.variant[i] < 0.66f -> amber
            else -> crimson
        }
        translate(left = px, top = py) {
            rotate(degrees = angle, pivot = Offset.Zero) {
                drawContext.canvas.save()
                drawContext.canvas.scale(s, s)
                drawPath(path = mapleTemplate, color = col.copy(alpha = 0.44f * intensity))
                drawContext.canvas.restore()
            }
        }
    }
}

private fun DrawScope.drawShootingStars(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    isLight: Boolean,
) {
    val starCol = if (isLight) Color(0xFF5D5794) else Color(0xFFEBF2FF)
    for (i in 0 until count) {
        val tw = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * (1.2f + pool.variant[i] * 1.8f) + pool.phase[i]))
        val r = (0.9f + pool.size[i] * 1.1f) * density * 0.55f
        drawCircle(
            color = starCol.copy(alpha = 0.24f * tw * intensity),
            radius = r,
            center = Offset(pool.x[i] * w, pool.y[i] * h * 0.72f),
        )
    }
    for (m in 0 until 3) {
        val cycle = ((t * 0.20f + m * 0.37f) % 1.0f)
        if (cycle > 0.46f) continue
        val fade = sin((cycle / 0.46f) * PI.toFloat()).coerceIn(0f, 1f)
        val sx = w * (0.25f + 0.28f * m + ((t * 0.20f + m * 0.37f).toInt() % 3) * 0.11f)
        val sy = h * (0.04f + 0.12f * m)
        val travel = w * 0.42f * (cycle / 0.46f)
        val hx = sx - travel
        val hy = sy + travel * 0.58f
        val tail = w * 0.12f
        drawLine(
            color = starCol.copy(alpha = 0.52f * fade * intensity),
            start = Offset(hx + tail, hy - tail * 0.58f),
            end = Offset(hx, hy),
            strokeWidth = 1.6f * density * 0.55f,
            cap = StrokeCap.Round,
        )
        drawCircle(
            color = starCol.copy(alpha = 0.70f * fade * intensity),
            radius = 2.2f * density * 0.55f,
            center = Offset(hx, hy),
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
    isLight: Boolean,
) {
    val core = if (isLight) Color(0xFFD69014) else Color(0xFFFFE985)
    for (i in 0 until count) {
        val px = pool.x[i] * w + sin(t * (0.38f + pool.variant[i] * 0.3f) + pool.phase[i]) * 28f
        val py = pool.y[i] * h + cos(t * (0.31f + pool.speed[i] * 0.2f) + pool.phase[i]) * 22f
        val pulse = (0.5f + 0.5f * sin(t * (1.0f + pool.variant[i] * 1.4f) + pool.phase[i])).pow(2.4f)
        val a = pulse * intensity
        if (a < 0.03f) continue
        val r = (2.2f + pool.size[i] * 2.2f) * density * 0.55f
        drawCircle(color = core.copy(alpha = 0.16f * a), radius = r * 2.8f, center = Offset(px, py))
        drawCircle(color = core.copy(alpha = 0.56f * a), radius = r, center = Offset(px, py))
    }
}

private fun DrawScope.drawRain(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    intensity: Float,
    isLight: Boolean,
) {
    val col = if (isLight) Color(0xFF47648C) else Color(0xFFC2DAFA)
    val len = 18f * density * 0.6f
    val stroke = 1.0f * density * 0.55f
    for (i in 0 until count) {
        val x = pool.x[i] * w
        val y = pool.y[i] * h
        val a = (0.14f + 0.18f * pool.variant[i]) * intensity
        drawLine(
            color = col.copy(alpha = a),
            start = Offset(x + len * 0.22f, y - len),
            end = Offset(x, y),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawBokeh(
    pool: AmbientParticlePool,
    count: Int,
    w: Float,
    h: Float,
    t: Float,
    intensity: Float,
    accent: Color,
) {
    for (i in 0 until count) {
        val driftX = sin(t * 0.16f + pool.phase[i]) * 26f
        val px = pool.x[i] * w + driftX
        val py = pool.y[i] * h
        val r = (28f + pool.size[i] * 38f) * density * 0.55f
        val col = if (pool.variant[i] > 0.5f) accent else Color(0xFFF5EFE6)
        drawCircle(
            color = col.copy(alpha = 0.085f * intensity),
            radius = r,
            center = Offset(px, py),
        )
    }
}
