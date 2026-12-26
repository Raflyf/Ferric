package dev.livelydesk.ferric.ui.components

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
import androidx.compose.ui.graphics.drawscope.Stroke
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

    val capacity = when (resolved) {
        "snow" -> 52
        "rain" -> 48
        "sakura", "autumn_maple" -> 28
        "shooting_stars" -> 34
        "fireflies" -> 24
        "bokeh" -> 14
        else -> 28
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

    LaunchedEffect(resolved, isResumed, powerSave) {
        var lastNanos = 0L
        var accumNanos = 0L
        val targetStepNanos = if (powerSave) 50_000_000L else 34_000_000L // ~20-29 fps cap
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
                pool.y[i] += dt * (0.056f * pool.speed[i])
                pool.x[i] += dt * (0.015f * pool.drift[i])
                if (pool.y[i] > 1.04f) pool.y[i] = -0.04f
                if (pool.x[i] < -0.04f) pool.x[i] = 1.04f
                if (pool.x[i] > 1.04f) pool.x[i] = -0.04f
            }
            "sakura", "autumn_maple" -> {
                pool.y[i] += dt * (0.062f * pool.speed[i])
                pool.x[i] -= dt * (0.028f * pool.speed[i])
                if (pool.y[i] > 1.06f) pool.y[i] = -0.06f
                if (pool.x[i] < -0.06f) pool.x[i] = 1.06f
            }
            "rain" -> {
                pool.y[i] += dt * (0.68f * pool.speed[i])
                pool.x[i] -= dt * (0.15f * pool.speed[i])
                if (pool.y[i] > 1.08f) {
                    pool.y[i] -= 1.16f
                    pool.x[i] = (pool.x[i] + 1.18f) % 1.0f
                }
            }
            "bokeh" -> {
                pool.y[i] -= dt * (0.018f * pool.speed[i])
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
    val base = if (isLight) Color(0xFF47638A) else Color(0xFFF4F8FF)
    for (i in 0 until count) {
        val sway = sin(t * (0.75f + pool.variant[i] * 0.6f) + pool.phase[i]) * 18f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val r = (2.2f + pool.size[i] * 3.4f) * density * 0.65f
        val twinkle = 0.78f + 0.22f * sin(t * 1.6f + pool.phase[i])
        val a = ((0.38f + 0.44f * pool.variant[i]) * intensity * twinkle).coerceIn(0f, 0.90f)
        val center = Offset(px, py)
        drawCircle(color = base.copy(alpha = a * 0.26f), radius = r * 2.1f, center = center)
        drawCircle(color = base.copy(alpha = a), radius = r, center = center)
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
    val c1 = if (isLight) Color(0xFFD95984) else Color(0xFFFFC9DD)
    val c2 = if (isLight) Color(0xFFC23D6B) else Color(0xFFFF98BE)
    for (i in 0 until count) {
        val sway = sin(t * 0.95f + pool.phase[i]) * 24f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val r = (5.4f + pool.size[i] * 5.8f) * density * 0.65f
        val angle = (t * (30f + pool.variant[i] * 42f) + pool.phase[i] * 57f) % 360f
        val tumble = (0.48f + 0.52f * kotlin.math.abs(sin(t * 1.25f + pool.phase[i])))
        val col = if (pool.variant[i] > 0.5f) c1 else c2
        path.reset()
        path.moveTo(0f, -r)
        path.cubicTo(r * 0.98f * tumble, -r * 0.62f, r * 0.88f * tumble, r * 0.55f, 0f, r)
        path.cubicTo(-r * 0.88f * tumble, r * 0.55f, -r * 0.98f * tumble, -r * 0.62f, 0f, -r)
        path.close()
        val alpha = ((0.54f + 0.28f * pool.variant[i]) * intensity).coerceIn(0f, 0.88f)
        translate(left = px, top = py) {
            rotate(degrees = angle, pivot = Offset.Zero) {
                drawPath(path = path, color = col.copy(alpha = alpha))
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
    val gold = Color(0xFFF6BA42)
    val amber = Color(0xFFEF7130)
    val crimson = Color(0xFFD6402E)
    for (i in 0 until count) {
        val sway = sin(t * 0.85f + pool.phase[i]) * 28f
        val px = pool.x[i] * w + sway
        val py = pool.y[i] * h
        val s = (6.6f + pool.size[i] * 5.8f) * density * 0.65f
        val angle = (t * (24f + pool.variant[i] * 36f) + pool.phase[i] * 57f) % 360f
        val col = when {
            pool.variant[i] < 0.33f -> gold
            pool.variant[i] < 0.66f -> amber
            else -> crimson
        }
        val alpha = ((0.56f + 0.28f * pool.variant[i]) * intensity).coerceIn(0f, 0.88f)
        translate(left = px, top = py) {
            rotate(degrees = angle, pivot = Offset.Zero) {
                drawContext.canvas.save()
                drawContext.canvas.scale(s, s)
                drawPath(path = mapleTemplate, color = col.copy(alpha = alpha))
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
    val starCol = if (isLight) Color(0xFF4D468A) else Color(0xFFF2F6FF)
    for (i in 0 until count) {
        val tw = 0.38f + 0.62f * (0.5f + 0.5f * sin(t * (1.3f + pool.variant[i] * 1.9f) + pool.phase[i]))
        val r = (1.3f + pool.size[i] * 1.5f) * density * 0.62f
        val c = Offset(pool.x[i] * w, pool.y[i] * h * 0.78f)
        drawCircle(
            color = starCol.copy(alpha = (0.48f * tw * intensity).coerceIn(0f, 0.82f)),
            radius = r,
            center = c,
        )
    }
    for (m in 0 until 3) {
        val cycle = ((t * 0.22f + m * 0.37f) % 1.0f)
        if (cycle > 0.52f) continue
        val fade = sin((cycle / 0.52f) * PI.toFloat()).coerceIn(0f, 1f)
        val sx = w * (0.28f + 0.26f * m + ((t * 0.22f + m * 0.37f).toInt() % 3) * 0.10f)
        val sy = h * (0.05f + 0.14f * m)
        val travel = w * 0.46f * (cycle / 0.52f)
        val hx = sx - travel
        val hy = sy + travel * 0.58f
        val tail = w * 0.16f
        drawLine(
            color = starCol.copy(alpha = (0.76f * fade * intensity).coerceIn(0f, 0.92f)),
            start = Offset(hx + tail, hy - tail * 0.58f),
            end = Offset(hx, hy),
            strokeWidth = 2.2f * density * 0.62f,
            cap = StrokeCap.Round,
        )
        drawCircle(
            color = starCol.copy(alpha = (0.34f * fade * intensity).coerceIn(0f, 0.55f)),
            radius = 5.4f * density * 0.62f,
            center = Offset(hx, hy),
        )
        drawCircle(
            color = starCol.copy(alpha = (0.92f * fade * intensity).coerceIn(0f, 0.98f)),
            radius = 2.8f * density * 0.62f,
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
    val core = if (isLight) Color(0xFFD6890A) else Color(0xFFFFED8A)
    for (i in 0 until count) {
        val px = pool.x[i] * w + sin(t * (0.40f + pool.variant[i] * 0.3f) + pool.phase[i]) * 30f
        val py = pool.y[i] * h + cos(t * (0.32f + pool.speed[i] * 0.2f) + pool.phase[i]) * 24f
        val pulse = (0.5f + 0.5f * sin(t * (1.0f + pool.variant[i] * 1.4f) + pool.phase[i])).pow(2.0f)
        val a = (pulse * intensity).coerceIn(0f, 1f)
        if (a < 0.04f) continue
        val r = (2.8f + pool.size[i] * 2.8f) * density * 0.65f
        val center = Offset(px, py)
        drawCircle(color = core.copy(alpha = (0.28f * a).coerceIn(0f, 0.45f)), radius = r * 3.2f, center = center)
        drawCircle(color = core.copy(alpha = (0.86f * a).coerceIn(0f, 0.95f)), radius = r, center = center)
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
    val col = if (isLight) Color(0xFF3E5B85) else Color(0xFFCEE3FF)
    val len = 24f * density * 0.68f
    val stroke = 1.35f * density * 0.62f
    for (i in 0 until count) {
        val x = pool.x[i] * w
        val y = pool.y[i] * h
        val a = ((0.28f + 0.32f * pool.variant[i]) * intensity).coerceIn(0f, 0.68f)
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
    val rimStroke = Stroke(width = 1.2f * density * 0.6f)
    for (i in 0 until count) {
        val driftX = sin(t * 0.18f + pool.phase[i]) * 28f
        val px = pool.x[i] * w + driftX
        val py = pool.y[i] * h
        val r = (30f + pool.size[i] * 42f) * density * 0.62f
        val col = if (pool.variant[i] > 0.5f) accent else Color(0xFFF6EFE6)
        val center = Offset(px, py)
        drawCircle(
            color = col.copy(alpha = (0.16f * intensity).coerceIn(0f, 0.28f)),
            radius = r,
            center = center,
        )
        drawCircle(
            color = col.copy(alpha = (0.24f * intensity).coerceIn(0f, 0.38f)),
            radius = r,
            center = center,
            style = rimStroke,
        )
    }
}
