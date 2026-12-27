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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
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

/**
 * Finite edge-taper curve on `[0, 1]`. Clamps `sin(u * PI.toFloat())` at `>= 0f` because
 * IEEE-754 float32 `PI.toFloat() = 3.1415927f > pi`, making `sin(1f * PI.toFloat())` negative
 * and `pow(fractional)` evaluate to `Float.NaN` (which causes Skia to drop the entire Path).
 */
internal fun seasonalEdgeTaper(u: Float, exponent: Float): Float =
    max(0f, sin(u.coerceIn(0f, 1f) * PI.toFloat())).pow(exponent)

private const val LEDGE_BINS = 24
private const val MAX_LEDGE_BIN = 2.45f
private const val MAX_BURST_PARTICLES = 32

/**
 * Non-snapshot, zero-recomposition holder for live UI surface top rims where snow, cherry petals,
 * maple leaves, rain droplets, stardust, and fireflies can physically land, progressively pile up
 * thicker over time, and scatter into sprite bursts when tapped or rubbed.
 */
class SeasonalLedgeRegistry(
    private val initialFill: Float = 1.08f,
) {
    internal class LedgeState(val id: String, seedFill: Float) {
        var leftRootPx: Float = 0f
        var topRootPx: Float = 0f
        var rightRootPx: Float = 0f
        var cornerRadiusPx: Float = 0f
        var visible: Boolean = false
        val bins = FloatArray(LEDGE_BINS) { idx ->
            val u = idx.toFloat() / (LEDGE_BINS - 1).toFloat()
            (seedFill + 0.22f * sin(u * PI.toFloat() * 3.0f + id.hashCode() * 0.7f))
                .coerceIn(0.45f, MAX_LEDGE_BIN)
        }
    }

    internal val ledges = ArrayList<LedgeState>(8)
    internal val groundBins = FloatArray(LEDGE_BINS) { idx ->
        val u = idx.toFloat() / (LEDGE_BINS - 1).toFloat()
        (initialFill * 0.95f + 0.26f * sin(u * PI.toFloat() * 4.0f + 0.6f))
            .coerceIn(0.55f, MAX_LEDGE_BIN)
    }

    // Fixed-size zero-allocation burst pool for raindrop splashes & interactive touch/rub scatter
    internal val burstX = FloatArray(MAX_BURST_PARTICLES)
    internal val burstY = FloatArray(MAX_BURST_PARTICLES)
    internal val burstVx = FloatArray(MAX_BURST_PARTICLES)
    internal val burstVy = FloatArray(MAX_BURST_PARTICLES)
    internal val burstLife = FloatArray(MAX_BURST_PARTICLES)
    internal val burstMaxLife = FloatArray(MAX_BURST_PARTICLES)
    internal val burstSize = FloatArray(MAX_BURST_PARTICLES)
    internal val burstSpin = FloatArray(MAX_BURST_PARTICLES)
    private var burstCursor = 0

    internal fun updateBounds(
        id: String,
        leftRootPx: Float,
        topRootPx: Float,
        rightRootPx: Float,
        cornerRadiusPx: Float,
        isVisible: Boolean,
    ) {
        val w = rightRootPx - leftRootPx
        val entry = findOrCreate(id)
        entry.leftRootPx = leftRootPx
        entry.topRootPx = topRootPx
        entry.rightRootPx = rightRootPx
        entry.cornerRadiusPx = cornerRadiusPx
        entry.visible = isVisible && w > 28f && topRootPx > 0f
    }

    internal fun setHidden(id: String) {
        for (i in 0 until ledges.size) {
            if (ledges[i].id == id) {
                ledges[i].visible = false
                return
            }
        }
    }

    internal fun resetAccumulation() {
        for (i in 0 until ledges.size) {
            val l = ledges[i]
            for (b in 0 until LEDGE_BINS) {
                val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
                l.bins[b] = (initialFill + 0.22f * sin(u * PI.toFloat() * 3.0f + i * 1.9f))
                    .coerceIn(0.45f, MAX_LEDGE_BIN)
            }
        }
        for (b in 0 until LEDGE_BINS) {
            val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
            groundBins[b] = (initialFill * 0.95f + 0.26f * sin(u * PI.toFloat() * 4.0f + 0.6f))
                .coerceIn(0.55f, MAX_LEDGE_BIN)
        }
        for (i in 0 until MAX_BURST_PARTICLES) {
            burstLife[i] = 0f
        }
    }

    internal fun addGroundDeposit(normU: Float, amount: Float) {
        val center = (normU.coerceIn(0f, 1f) * (LEDGE_BINS - 1)).roundToInt()
        for (d in -2..2) {
            val idx = center + d
            if (idx in 0 until LEDGE_BINS) {
                val w = when (abs(d)) {
                    0 -> 1.0f
                    1 -> 0.65f
                    else -> 0.28f
                }
                groundBins[idx] = (groundBins[idx] + amount * w).coerceAtMost(MAX_LEDGE_BIN)
            }
        }
    }

    internal fun addDeposit(ledge: LedgeState, normU: Float, amount: Float) {
        val center = (normU.coerceIn(0f, 1f) * (LEDGE_BINS - 1)).roundToInt()
        for (d in -2..2) {
            val idx = center + d
            if (idx in 0 until LEDGE_BINS) {
                val w = when (abs(d)) {
                    0 -> 1.0f
                    1 -> 0.65f
                    else -> 0.28f
                }
                ledge.bins[idx] = (ledge.bins[idx] + amount * w).coerceAtMost(MAX_LEDGE_BIN)
            }
        }
    }

    internal fun spawnBurst(
        rootX: Float,
        rootY: Float,
        vx: Float,
        vy: Float,
        maxLifeSec: Float,
        sizeFactor: Float,
    ) {
        val slot = burstCursor
        burstCursor = (burstCursor + 1) % MAX_BURST_PARTICLES
        burstX[slot] = rootX
        burstY[slot] = rootY
        burstVx[slot] = vx
        burstVy[slot] = vy
        burstLife[slot] = maxLifeSec
        burstMaxLife[slot] = maxLifeSec
        burstSize[slot] = sizeFactor
        burstSpin[slot] = if ((slot and 1) == 0) 210f else -190f
    }

    /** Gently brush / scatter snow, petals, leaves, or droplets off a UI ledge on tap or rub. */
    fun triggerScatter(id: String, touchRootX: Float, count: Int = 8) {
        val ledge = ledges.firstOrNull { it.id == id && it.visible } ?: return
        val w = (ledge.rightRootPx - ledge.leftRootPx).coerceAtLeast(1f)
        val u = ((touchRootX - ledge.leftRootPx) / w).coerceIn(0f, 1f)
        val center = (u * (LEDGE_BINS - 1)).roundToInt()
        for (d in -4..4) {
            val idx = center + d
            if (idx in 0 until LEDGE_BINS) {
                val falloff = 1f - abs(d) / 4.6f
                ledge.bins[idx] = (ledge.bins[idx] * (1f - 0.58f * falloff)).coerceAtLeast(0.34f)
            }
        }
        val baseSeed = touchRootX.toInt() xor (System.nanoTime().toInt() and 0xFFFF)
        val n = count.coerceIn(3, 10)
        for (k in 0 until n) {
            val angle = -PI.toFloat() * (0.14f + 0.72f * (k / (n - 1).coerceAtLeast(1).toFloat()))
            val spd = 72f + ((baseSeed + k * 41) and 0x3F).toFloat() * 1.9f
            spawnBurst(
                rootX = touchRootX + (k - n / 2) * 6f,
                rootY = ledge.topRootPx - 4f,
                vx = cos(angle) * spd,
                vy = sin(angle) * spd - 34f,
                maxLifeSec = 0.62f + (k % 3) * 0.16f,
                sizeFactor = 0.85f + (k % 3) * 0.25f,
            )
        }
    }

    internal fun stepBursts(dt: Float, gravityPxPerSec2: Float) {
        for (i in 0 until MAX_BURST_PARTICLES) {
            if (burstLife[i] > 0f) {
                burstLife[i] = (burstLife[i] - dt).coerceAtLeast(0f)
                burstX[i] += burstVx[i] * dt
                burstY[i] += burstVy[i] * dt
                burstVy[i] += gravityPxPerSec2 * dt
            }
        }
    }

    internal fun stepAmbientBuildup(dt: Float) {
        // Progressive accumulation so snowdrifts, petal beds, and autumn leaf piles grow visibly
        // thicker the longer the seasonal effect runs, and recover naturally after brushing.
        val rate = dt * 0.06f
        for (i in 0 until ledges.size) {
            val l = ledges[i]
            if (!l.visible) continue
            for (b in 0 until LEDGE_BINS) {
                if (l.bins[b] < MAX_LEDGE_BIN) {
                    l.bins[b] = (l.bins[b] + rate).coerceAtMost(MAX_LEDGE_BIN)
                }
            }
        }
        for (b in 0 until LEDGE_BINS) {
            if (groundBins[b] < MAX_LEDGE_BIN) {
                groundBins[b] = (groundBins[b] + rate * 0.9f).coerceAtMost(MAX_LEDGE_BIN)
            }
        }
    }

    private fun findOrCreate(id: String): LedgeState {
        for (i in 0 until ledges.size) {
            if (ledges[i].id == id) return ledges[i]
        }
        val created = LedgeState(id, initialFill)
        ledges.add(created)
        return created
    }
}

val LocalSeasonalLedges = compositionLocalOf<SeasonalLedgeRegistry?> { null }

/**
 * Registers a rounded UI pill, bar, or card as an interactive seasonal landing ledge (zero
 * recomposition, clip-safe for scrolling lists, and non-consuming tap + rub touch observer so all
 * buttons, taps, and scrolls continue working normally).
 */
fun Modifier.reportSeasonalLedge(
    id: String,
    cornerRadius: Dp = 24.dp,
    minTopDp: Dp = 0.dp,
): Modifier = composed {
    val registry = LocalSeasonalLedges.current ?: return@composed this
    val density = LocalDensity.current
    val cornerPx = with(density) { cornerRadius.toPx() }
    val minTopPx = with(density) { minTopDp.toPx() }
    val latestOriginX = remember { floatArrayOf(0f) }

    DisposableEffect(registry, id) {
        onDispose { registry.setHidden(id) }
    }

    this
        .onGloballyPositioned { coords ->
            if (!coords.isAttached) {
                registry.setHidden(id)
                return@onGloballyPositioned
            }
            val pos = coords.positionInRoot()
            val vis = coords.boundsInRoot()
            val widthPx = coords.size.width.toFloat()
            val topUnclipped = pos.y >= vis.top - 3f && vis.height > 12f && pos.y >= minTopPx
            latestOriginX[0] = pos.x
            registry.updateBounds(
                id = id,
                leftRootPx = pos.x,
                topRootPx = pos.y,
                rightRootPx = pos.x + widthPx,
                cornerRadiusPx = cornerPx,
                isVisible = topUnclipped,
            )
        }
        .pointerInput(registry, id) {
            awaitPointerEventScope {
                var lastBrushX = Float.NaN
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull()
                    if (change == null || !change.pressed) {
                        lastBrushX = Float.NaN
                        continue
                    }
                    val rootX = latestOriginX[0] + change.position.x
                    if (!change.previousPressed) {
                        lastBrushX = rootX
                        registry.triggerScatter(id, rootX, count = 8)
                    } else if (lastBrushX.isNaN() || abs(rootX - lastBrushX) >= 18f) {
                        lastBrushX = rootX
                        registry.triggerScatter(id, rootX, count = 4)
                    }
                }
            }
        }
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
 * Runs at native display VSync refresh rate (60/90/120 Hz; clean half-rate under Power Saver)
 * using tiny pre-baked procedural offscreen sprites blitted with zero per-frame heap allocations,
 * plus interactive physical accumulation along registered UI ledges (`LocalSeasonalLedges`).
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
    ledgeRegistry: SeasonalLedgeRegistry? = LocalSeasonalLedges.current,
    allowedLedgeIds: Set<String>? = null,
    paused: Boolean = false,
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
    val latestAllowedLedges by rememberUpdatedState(allowedLedgeIds)
    if (resolved == "off" || clampedIntensity <= 0.01f) return

    val powerSave = remember(isResumed) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
    }

    val baseCapacity = when (resolved) {
        "snow" -> 42
        "rain" -> 36
        "sakura" -> 22
        "autumn_maple" -> 20
        "shooting_stars" -> 24
        "fireflies" -> 16
        "bokeh" -> 12
        else -> 20
    }
    val capacity = baseCapacity.coerceAtMost(maxParticles.coerceAtLeast(6))
    val pool = remember(resolved, capacity) { AmbientParticlePool(capacity, resolved.hashCode().toLong()) }
    val accentArgb = accentColor.toArgb()
    val spriteAccentKey = if (resolved == "bokeh") accentArgb else 0
    val spriteSet = remember(resolved, isLightSurface, spriteAccentKey) {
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
    val ledgeFillPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
    val ledgeShadowPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
    val ledgePath = remember { AndroidPath() }
    // Overlay bounds in root coordinates (updated silently without triggering recomposition)
    val overlayRootPos = remember { floatArrayOf(0f, 0f, 0f, 0f) } // x, y, width, height

    LaunchedEffect(resolved, ledgeRegistry) {
        ledgeRegistry?.resetAccumulation()
    }

    val frameTick = remember { mutableLongStateOf(0L) }
    val elapsedState = remember { floatArrayOf(0f) }

    LaunchedEffect(resolved, isResumed, paused, powerSave, ledgeRegistry) {
        if (!isResumed || paused) return@LaunchedEffect
        var lastNanos = 0L
        var powerSaveSkip = false
        while (true) {
            withFrameNanos { now ->
                if (lastNanos == 0L) {
                    lastNanos = now
                    return@withFrameNanos
                }
                if (powerSave) {
                    powerSaveSkip = !powerSaveSkip
                    if (powerSaveSkip) return@withFrameNanos
                }
                val dtNanos = (now - lastNanos).coerceIn(1_000_000L, 64_000_000L)
                lastNanos = now
                val dt = (dtNanos / 1_000_000_000f) * latestSpeed
                elapsedState[0] = (elapsedState[0] + dt) % 6283.18f
                advancePool(
                    pool = pool,
                    effect = resolved,
                    dt = dt,
                    elapsed = elapsedState[0],
                    overlayRootPos = overlayRootPos,
                    ledges = ledgeRegistry,
                    allowedLedgeIds = latestAllowedLedges,
                )
                if (ledgeRegistry != null) {
                    ledgeRegistry.stepAmbientBuildup(dt)
                    val grav = if (resolved == "rain") 520f else 220f
                    ledgeRegistry.stepBursts(dt, grav)
                }
                frameTick.longValue++
            }
        }
    }

    val activeCount = if (powerSave) (capacity / 2).coerceAtLeast(6) else capacity

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                val p = coords.positionInRoot()
                overlayRootPos[0] = p.x
                overlayRootPos[1] = p.y
                overlayRootPos[2] = coords.size.width.toFloat()
                overlayRootPos[3] = coords.size.height.toFloat()
            },
    ) {
        if (paused) return@Canvas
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
        if (ledgeRegistry != null) {
            drawSeasonalLedges(
                effect = resolved,
                registry = ledgeRegistry,
                allowedLedgeIds = latestAllowedLedges,
                originX = overlayRootPos[0],
                originY = overlayRootPos[1],
                t = t,
                intensity = clampedIntensity,
                isLight = isLightSurface,
                accentArgb = accentArgb,
                sprites = spriteSet,
                matrix = drawMatrix,
                paint = drawPaint,
                fillPaint = ledgeFillPaint,
                shadowPaint = ledgeShadowPaint,
                path = ledgePath,
            )
        }
    }
}

private fun advancePool(
    pool: AmbientParticlePool,
    effect: String,
    dt: Float,
    elapsed: Float,
    overlayRootPos: FloatArray,
    ledges: SeasonalLedgeRegistry?,
    allowedLedgeIds: Set<String>?,
) {
    val n = pool.cap
    val wind = sin(elapsed * 0.24f) * 0.014f
    val ovX = overlayRootPos[0]
    val ovY = overlayRootPos[1]
    val ovW = overlayRootPos[2]
    val ovH = overlayRootPos[3]
    val canCollide = ovW > 20f && ovH > 20f &&
        (effect == "snow" || effect == "sakura" || effect == "autumn_maple" || effect == "rain")

    for (i in 0 until n) {
        val prevY = pool.y[i]
        when (effect) {
            "snow" -> {
                val depthFactor = 0.48f + pool.depth[i] * 0.72f
                pool.y[i] += dt * (0.048f * pool.speed[i] * depthFactor)
                pool.x[i] += dt * ((0.012f * pool.drift[i] + wind) * depthFactor)
                if (pool.y[i] > 1.07f) pool.y[i] = -0.07f
                if (pool.x[i] < -0.07f) pool.x[i] = 1.07f
                if (pool.x[i] > 1.07f) pool.x[i] = -0.07f
            }
            "sakura" -> {
                pool.y[i] += dt * (0.052f * pool.speed[i])
                pool.x[i] -= dt * (0.028f * pool.speed[i] - wind * 0.8f)
                if (pool.y[i] > 1.08f) pool.y[i] = -0.08f
                if (pool.x[i] < -0.08f) pool.x[i] = 1.08f
                if (pool.x[i] > 1.08f) pool.x[i] = -0.08f
            }
            "autumn_maple" -> {
                pool.y[i] += dt * (0.045f * pool.speed[i])
                pool.x[i] -= dt * (0.020f * pool.speed[i] - wind)
                if (pool.y[i] > 1.09f) pool.y[i] = -0.09f
                if (pool.x[i] < -0.09f) pool.x[i] = 1.09f
                if (pool.x[i] > 1.09f) pool.x[i] = -0.09f
            }
            "rain" -> {
                val depthFactor = 0.58f + pool.depth[i] * 0.82f
                pool.y[i] += dt * (0.72f * pool.speed[i] * depthFactor)
                pool.x[i] -= dt * (0.15f * pool.speed[i] * depthFactor)
                if (pool.y[i] > 1.12f) {
                    pool.y[i] -= 1.24f
                    pool.x[i] = (((pool.x[i] + 1.20f) % 1.0f) + 1.0f) % 1.0f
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

        // Physical landing deposit on visible UI ledges WITHOUT blocking falling snow/petals/leaves,
        // so every flake continues drifting past top cards all the way to the bottom of the screen.
        if (canCollide && pool.y[i] > prevY && ledges != null) {
            val prevRootY = ovY + prevY * ovH
            val curRootY = ovY + pool.y[i] * ovH
            val curRootX = ovX + pool.x[i] * ovW
            if (prevY < 1.0f && pool.y[i] >= 1.0f) {
                ledges.addGroundDeposit(pool.x[i], if (effect == "rain") 0.05f else 0.06f)
            }
            if (pool.depth[i] > 0.30f) {
                for (lIdx in 0 until ledges.ledges.size) {
                    val ledge = ledges.ledges[lIdx]
                    if (!ledge.visible) continue
                    if (allowedLedgeIds != null && ledge.id !in allowedLedgeIds) continue
                    val inset = ledge.cornerRadiusPx * 0.25f
                    if (prevRootY <= ledge.topRootPx + 3f &&
                        curRootY >= ledge.topRootPx - 1f &&
                        curRootX >= ledge.leftRootPx + inset &&
                        curRootX <= ledge.rightRootPx - inset
                    ) {
                        val w = (ledge.rightRootPx - ledge.leftRootPx).coerceAtLeast(1f)
                        val u = (curRootX - ledge.leftRootPx) / w
                        if (effect == "rain") {
                            ledges.addDeposit(ledge, u, 0.09f)
                            val vx = (pool.variant[i] - 0.5f) * 125f
                            ledges.spawnBurst(
                                rootX = curRootX,
                                rootY = ledge.topRootPx - 1f,
                                vx = vx,
                                vy = -(64f + pool.depth[i] * 68f),
                                maxLifeSec = 0.34f,
                                sizeFactor = 0.85f,
                            )
                            if ((i and 3) == 0) {
                                pool.y[i] = -0.06f
                                pool.x[i] = (((pool.x[i] + 0.37f) % 1.0f) + 1.0f) % 1.0f
                            }
                        } else {
                            ledges.addDeposit(ledge, u, 0.055f)
                        }
                        break
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawSeasonalLedges(
    effect: String,
    registry: SeasonalLedgeRegistry,
    allowedLedgeIds: Set<String>?,
    originX: Float,
    originY: Float,
    t: Float,
    intensity: Float,
    isLight: Boolean,
    accentArgb: Int,
    sprites: SeasonalSpriteSet,
    matrix: Matrix,
    paint: AndroidPaint,
    fillPaint: AndroidPaint,
    shadowPaint: AndroidPaint,
    path: AndroidPath,
) {
    val canvas = drawContext.canvas.nativeCanvas
    val alphaScale = intensity.coerceIn(0.15f, 1f)

    for (lIdx in 0 until registry.ledges.size) {
        val ledge = registry.ledges[lIdx]
        if (!ledge.visible) continue
        if (allowedLedgeIds != null && ledge.id !in allowedLedgeIds) continue
        val left = ledge.leftRootPx - originX
        val right = ledge.rightRootPx - originX
        val top = ledge.topRootPx - originY
        val w = right - left
        if (w < 24f || top < -12f || top > size.height + 24f) continue
        val corner = min(ledge.cornerRadiusPx, w * 0.25f)
        val startX = left + corner * 0.42f
        val endX = right - corner * 0.42f
        val span = (endX - startX).coerceAtLeast(12f)

        when (effect) {
            "snow" -> {
                // Progressively thickening pillowy snowdrift hugging the rounded top rim
                val unitH = (10.5f * density) * (0.70f + 0.30f * alphaScale)
                path.reset()
                path.moveTo(startX, top + 2.6f * density)
                var prevX = startX
                var prevY = top
                for (b in 0 until LEDGE_BINS) {
                    val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
                    val x = startX + u * span
                    // Clamp sin() >= 0 because float32 PI (3.1415927f) > pi makes sin(PI) negative -> pow() NaN!
                    val edgeTaper = seasonalEdgeTaper(u, 0.28f)
                    val ripple = 0.82f + 0.16f * sin(u * 18f + lIdx * 2.1f) + 0.09f * cos(u * 33f - lIdx)
                    val hPx = (ledge.bins[b] * unitH * edgeTaper * ripple).coerceAtLeast(1.8f * density)
                    val y = top - hPx
                    if (b == 0) {
                        path.lineTo(x, y)
                    } else {
                        val mx = (prevX + x) * 0.5f
                        val my = (prevY + y) * 0.5f
                        path.quadTo(prevX, prevY, mx, my)
                    }
                    prevX = x
                    prevY = y
                }
                path.lineTo(endX, top + 2.6f * density)
                // Soft scalloped icy underside hugging just below the top pill border
                path.quadTo(
                    (startX + endX) * 0.5f,
                    top + 4.2f * density,
                    startX,
                    top + 2.6f * density,
                )
                path.close()

                // Rich icy-blue rim shadow so the snowdrift pops cleanly on both bright & dark cards
                shadowPaint.style = AndroidPaint.Style.FILL
                shadowPaint.color = if (isLight) {
                    argb(0.68f * (0.65f + 0.35f * alphaScale), 68, 108, 168)
                } else {
                    argb(0.76f * (0.65f + 0.35f * alphaScale), 118, 174, 240)
                }
                canvas.save()
                canvas.translate(0f, 2.1f * density)
                canvas.drawPath(path, shadowPaint)
                canvas.restore()

                // Luminous sculpted snowdrift pillow body
                fillPaint.style = AndroidPaint.Style.FILL
                fillPaint.color = if (isLight) {
                    argb(0.95f * (0.72f + 0.28f * alphaScale), 232, 242, 255)
                } else {
                    argb(0.98f * (0.72f + 0.28f * alphaScale), 246, 250, 255)
                }
                canvas.drawPath(path, fillPaint)

                // Crisp bright sunlit highlight crest along the top ridge
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeWidth = 1.6f * density
                shadowPaint.color = argb(0.98f * (0.75f + 0.25f * alphaScale), 255, 255, 255)
                canvas.drawPath(path, shadowPaint)

                // Subtle twinkling frost micro-crystals along the snow crest
                fillPaint.color = argb(0.98f * (0.75f + 0.25f * alphaScale), 255, 255, 255)
                for (g in 0 until 5) {
                    val u = 0.14f + g * 0.18f
                    val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                    val tw = max(0f, sin(t * 2.4f + g * 2.1f + lIdx))
                    val spark = tw * tw * tw
                    if (spark > 0.18f && ledge.bins[bin] > 0.25f) {
                        val sx = startX + u * span
                        val sy = top - ledge.bins[bin] * unitH * seasonalEdgeTaper(u, 0.28f)
                        fillPaint.alpha = (spark * 245f).roundToInt().coerceIn(0, 255)
                        canvas.drawCircle(sx, sy, (1.6f + spark * 1.4f) * density, fillPaint)
                    }
                }
            }
            "sakura" -> {
                val list = sprites.sprites
                if (list.isNotEmpty()) {
                    // 2-tier overlapping floral cushion that grows denser & deeper over time
                    val baseSlots = (span / (15f * density)).toInt().coerceIn(6, 22)
                    for (layer in 0..1) {
                        val slots = if (layer == 0) baseSlots else (baseSlots * 3) / 4
                        for (k in 0 until slots) {
                            val u = (k + 0.5f + layer * 0.22f) / slots.toFloat()
                            if (u <= 0.02f || u >= 0.98f) continue
                            val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                            val lvl = ledge.bins[bin]
                            val layerLvl = (lvl - layer * 0.45f).coerceAtLeast(0f)
                            if (layerLvl < 0.14f) continue
                            val edgeTaper = seasonalEdgeTaper(u, 0.35f)
                            val px = startX + u * span + sin(k * 2.7f + layer * 3.1f) * 3.5f * density
                            val py = top - (1.2f + layer * 3.4f + min(layerLvl, 1.35f) * 3.2f) * density * edgeTaper
                            val bmp = list[(k + lIdx + layer) % list.size]
                            val targetPx = (13.5f + min(layerLvl, 1.3f) * 7.5f) * density
                            val sc = targetPx / bmp.width.toFloat()
                            val tiltDeg = ((k * 43 + lIdx * 19 + layer * 31) % 120 - 60).toFloat() + sin(t * 1.4f + k) * 3.5f
                            val petalAlpha = ((0.76f + 0.20f * alphaScale) * min(layerLvl * 1.6f, 1f)).coerceIn(0f, 0.96f)
                            blitSprite(
                                bmp = bmp,
                                cx = px,
                                cy = py,
                                scaleX = sc,
                                scaleY = sc * 0.64f,
                                rotationDeg = tiltDeg,
                                alpha = petalAlpha,
                                matrix = matrix,
                                paint = paint,
                            )
                        }
                    }
                }
            }
            "autumn_maple" -> {
                val list = sprites.sprites
                if (list.isNotEmpty()) {
                    // 2-tier overlapping golden/amber/crimson autumn leaf drift
                    val baseSlots = (span / (19f * density)).toInt().coerceIn(5, 18)
                    for (layer in 0..1) {
                        val slots = if (layer == 0) baseSlots else (baseSlots * 3) / 4
                        for (k in 0 until slots) {
                            val u = (k + 0.5f + layer * 0.25f) / slots.toFloat()
                            if (u <= 0.02f || u >= 0.98f) continue
                            val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                            val lvl = ledge.bins[bin]
                            val layerLvl = (lvl - layer * 0.45f).coerceAtLeast(0f)
                            if (layerLvl < 0.14f) continue
                            val edgeTaper = seasonalEdgeTaper(u, 0.35f)
                            val px = startX + u * span + sin(k * 3.1f + layer * 2.3f) * 4f * density
                            val py = top - (1.4f + layer * 3.8f + min(layerLvl, 1.35f) * 3.6f) * density * edgeTaper
                            val bmp = list[(k + lIdx + layer) % list.size]
                            val targetPx = (16f + min(layerLvl, 1.3f) * 8.5f) * density
                            val sc = targetPx / bmp.width.toFloat()
                            val tiltDeg = ((k * 57 + lIdx * 23 + layer * 37) % 130 - 65).toFloat() + sin(t * 1.1f + k) * 2.5f
                            val leafAlpha = ((0.78f + 0.18f * alphaScale) * min(layerLvl * 1.6f, 1f)).coerceIn(0f, 0.96f)
                            blitSprite(
                                bmp = bmp,
                                cx = px,
                                cy = py,
                                scaleX = sc,
                                scaleY = sc * 0.62f,
                                rotationDeg = tiltDeg,
                                alpha = leafAlpha,
                                matrix = matrix,
                                paint = paint,
                            )
                        }
                    }
                }
            }
            "rain" -> {
                // Glossy pooling wet rim + progressively swelling water droplets + specular glints
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeWidth = 2.2f * density
                shadowPaint.color = if (isLight) {
                    argb(0.58f * alphaScale, 56, 94, 148)
                } else {
                    argb(0.68f * alphaScale, 198, 232, 255)
                }
                canvas.drawLine(startX, top + 0.5f * density, endX, top + 0.5f * density, shadowPaint)

                val beads = (span / (18f * density)).toInt().coerceIn(6, 20)
                fillPaint.style = AndroidPaint.Style.FILL
                for (k in 0 until beads) {
                    val u = (k + 0.45f) / beads.toFloat()
                    val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                    val lvl = ledge.bins[bin]
                    if (lvl < 0.16f) continue
                    val bx = startX + u * span + sin(k * 4.3f) * 3f * density
                    val br = (2.2f + min(lvl, 1.6f) * 2.3f + 0.4f * sin(t * 2.2f + k)) * density
                    fillPaint.color = if (isLight) {
                        argb(0.72f * alphaScale, 68, 108, 162)
                    } else {
                        argb(0.80f * alphaScale, 186, 226, 255)
                    }
                    canvas.drawOval(bx - br * 1.3f, top - br * 1.05f, bx + br * 1.3f, top + br * 0.55f, fillPaint)
                    fillPaint.color = argb(0.95f * alphaScale, 255, 255, 255)
                    canvas.drawCircle(bx - br * 0.34f, top - br * 0.38f, br * 0.32f, fillPaint)
                }
            }
            "shooting_stars" -> {
                // Luminous cosmic stardust frost ribbon + perched twinkling diffraction stars
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeWidth = 2.0f * density
                shadowPaint.color = if (isLight) {
                    argb(0.48f * alphaScale, 76, 72, 150)
                } else {
                    argb(0.58f * alphaScale, 194, 224, 255)
                }
                canvas.drawLine(startX, top, endX, top, shadowPaint)
                val starList = sprites.sprites
                if (starList.isNotEmpty()) {
                    val count = (span / (38f * density)).toInt().coerceIn(4, 10)
                    for (k in 0 until count) {
                        val u = (k + 0.5f) / count.toFloat()
                        val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                        val lvl = ledge.bins[bin]
                        val tw = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * (1.5f + k * 0.4f) + k * 2.3f)).pow(2f)
                        val bmp = starList[k % starList.size]
                        val sc = ((9.5f + min(lvl, 1.5f) * 3.5f + (k % 2) * 3f) * density) / bmp.width.toFloat()
                        blitSprite(
                            bmp = bmp,
                            cx = startX + u * span,
                            cy = top - (1.0f + (k % 2) * 1.8f) * density,
                            scaleX = sc,
                            scaleY = sc,
                            rotationDeg = 0f,
                            alpha = (0.85f * tw * alphaScale).coerceIn(0f, 0.96f),
                            matrix = matrix,
                            paint = paint,
                        )
                    }
                }
            }
            "fireflies" -> {
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeWidth = 2.0f * density
                shadowPaint.color = argb(0.32f * alphaScale, 255, 200, 74)
                canvas.drawLine(startX, top, endX, top, shadowPaint)
                val ffList = sprites.sprites
                if (ffList.isNotEmpty()) {
                    val count = (span / (64f * density)).toInt().coerceIn(3, 7)
                    for (k in 0 until count) {
                        val u = ((k + 0.5f) / count.toFloat() + sin(t * 0.35f + k * 2.4f) * 0.04f).coerceIn(0.06f, 0.94f)
                        val wave = 0.5f + 0.5f * sin(t * (1.1f + k * 0.35f) + k * 3.1f)
                        val pulse = 0.22f + 0.78f * (wave * wave * wave)
                        val bmp = ffList[k % ffList.size]
                        val sc = ((18f + (k % 3) * 4f) * density) / bmp.width.toFloat()
                        blitSprite(
                            bmp = bmp,
                            cx = startX + u * span,
                            cy = top - (3.0f + wave * 3.8f) * density,
                            scaleX = sc,
                            scaleY = sc,
                            rotationDeg = 0f,
                            alpha = (0.90f * pulse * alphaScale).coerceIn(0f, 0.98f),
                            matrix = matrix,
                            paint = paint,
                        )
                    }
                }
            }
            "bokeh" -> {
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeWidth = 2.6f * density
                shadowPaint.color = argbWithAlpha(accentArgb, 0.45f * alphaScale)
                canvas.drawLine(startX, top, endX, top, shadowPaint)
                val bList = sprites.sprites
                if (bList.isNotEmpty()) {
                    val count = (span / (48f * density)).toInt().coerceIn(3, 8)
                    for (k in 0 until count) {
                        val u = (k + 0.5f) / count.toFloat()
                        val bmp = bList[k % bList.size]
                        val breath = 0.85f + 0.15f * sin(t * 0.9f + k * 1.9f)
                        val sc = ((16f + (k % 3) * 5f) * density * breath) / bmp.width.toFloat()
                        blitSprite(
                            bmp = bmp,
                            cx = startX + u * span,
                            cy = top - 2.5f * density,
                            scaleX = sc,
                            scaleY = sc,
                            rotationDeg = 0f,
                            alpha = (0.55f * alphaScale).coerceIn(0f, 0.75f),
                            matrix = matrix,
                            paint = paint,
                        )
                    }
                }
            }
        }
    }

    // Sculpted ground snowbank along the very bottom of the screen so accumulation is always visible
    if (effect == "snow" && size.height > 180f) {
        val baseTop = size.height
        val unitH = (8.2f * density) * (0.68f + 0.32f * alphaScale)
        path.reset()
        path.moveTo(0f, baseTop)
        var prevX = 0f
        var prevY = baseTop
        for (b in 0 until LEDGE_BINS) {
            val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
            val x = u * size.width
            val wave = 0.78f + 0.20f * sin(u * PI.toFloat() * 3.2f + 0.4f) + 0.12f * cos(u * PI.toFloat() * 6.5f)
            val hPx = (registry.groundBins[b] * unitH * wave).coerceAtLeast(3.5f * density)
            val y = baseTop - hPx
            if (b == 0) {
                path.lineTo(x, y)
            } else {
                path.quadTo(prevX, prevY, (prevX + x) * 0.5f, (prevY + y) * 0.5f)
            }
            prevX = x
            prevY = y
        }
        path.lineTo(size.width, prevY)
        path.lineTo(size.width, baseTop)
        path.close()

        shadowPaint.style = AndroidPaint.Style.FILL
        shadowPaint.color = if (isLight) {
            argb(0.45f * alphaScale, 82, 122, 178)
        } else {
            argb(0.55f * alphaScale, 124, 176, 240)
        }
        canvas.save()
        canvas.translate(0f, -1.8f * density)
        canvas.drawPath(path, shadowPaint)
        canvas.restore()

        fillPaint.style = AndroidPaint.Style.FILL
        fillPaint.color = if (isLight) {
            argb(0.84f * alphaScale, 232, 242, 255)
        } else {
            argb(0.88f * alphaScale, 244, 249, 255)
        }
        canvas.drawPath(path, fillPaint)
    }

    // Draw live scatter / raindrop splash bursts using crisp seasonal sprites (zero alloc!)
    val burstSprites = sprites.sprites
    fillPaint.style = AndroidPaint.Style.FILL
    for (i in 0 until MAX_BURST_PARTICLES) {
        val rem = registry.burstLife[i]
        if (rem <= 0f) continue
        val frac = (rem / registry.burstMaxLife[i].coerceAtLeast(0.01f)).coerceIn(0f, 1f)
        val bx = registry.burstX[i] - originX
        val by = registry.burstY[i] - originY
        if (effect != "rain" && burstSprites.isNotEmpty()) {
            val bmp = burstSprites[i % burstSprites.size]
            val targetPx = (10f + registry.burstSize[i] * 7.5f) * density * (0.45f + 0.55f * frac)
            val sc = targetPx / bmp.width.toFloat()
            val rot = (registry.burstSpin[i] * (registry.burstMaxLife[i] - rem)) % 360f
            blitSprite(
                bmp = bmp,
                cx = bx,
                cy = by,
                scaleX = sc,
                scaleY = sc,
                rotationDeg = rot,
                alpha = (0.94f * frac).coerceIn(0f, 0.96f),
                matrix = matrix,
                paint = paint,
            )
        } else {
            val br = (2.1f + registry.burstSize[i] * 2.2f) * density * (0.45f + 0.55f * frac)
            fillPaint.color = if (isLight) argb(0.84f * frac, 62, 102, 158) else argb(0.92f * frac, 218, 240, 255)
            canvas.drawCircle(bx, by, br, fillPaint)
            fillPaint.color = argb(0.95f * frac, 255, 255, 255)
            canvas.drawCircle(bx - br * 0.28f, by - br * 0.28f, br * 0.30f, fillPaint)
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

    val meteorBmp = sprites.secondary ?: return
    val meteorAngleDeg = 145f
    val dirX = cos(meteorAngleDeg * PI.toFloat() / 180f)
    val dirY = sin(meteorAngleDeg * PI.toFloat() / 180f)
    for (m in 0 until 2) {
        val raw = t * 0.18f + m * 0.47f
        val cycle = raw % 1.0f
        val periodIdx = raw.toInt()
        if (cycle > 0.45f) continue
        val u = cycle / 0.45f
        val fade = seasonalEdgeTaper(u, 0.75f).coerceIn(0f, 1f)
        val sx = w * (0.34f + 0.28f * m + ((periodIdx * 13 + m * 7) % 5) * 0.055f)
        val sy = h * (0.04f + 0.16f * m + ((periodIdx * 5 + m * 3) % 4) * 0.04f)
        val travel = w * 0.56f * u
        val hx = sx + dirX * travel
        val hy = sy + dirY * travel
        val meteorLenPx = (95f + m * 28f) * density * (0.65f + 0.45f * fade)
        val scX = meteorLenPx / meteorBmp.width.toFloat()
        val scY = (20f * density) / meteorBmp.height.toFloat()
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
    val angleDeg = 12.5f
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

    val rippleRgb = if (isLight) 0x3E5B85 else 0xCBE4FF
    ripplePaint.strokeWidth = 1.1f * density
    val canvas = drawContext.canvas.nativeCanvas
    for (r in 0 until 4) {
        val raw = t * 0.85f + r * 0.27f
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

private fun bakeSnowflakeDendrite(size: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.43f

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
            c.drawLine(cx, cy, cx, cy - r * 0.96f, mainP)
            val y1 = cy - r * 0.42f
            val b1 = r * 0.28f
            c.drawLine(cx, y1, cx - b1 * 0.866f, y1 - b1 * 0.5f, subP)
            c.drawLine(cx, y1, cx + b1 * 0.866f, y1 - b1 * 0.5f, subP)
            val y2 = cy - r * 0.70f
            val b2 = r * 0.21f
            c.drawLine(cx, y2, cx - b2 * 0.866f, y2 - b2 * 0.5f, subP)
            c.drawLine(cx, y2, cx + b2 * 0.866f, y2 - b2 * 0.5f, subP)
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

private fun bakeSnowflakeStellarPlate(size: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.42f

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
        spear.reset()
        spear.moveTo(cx, cy - r * 0.98f)
        spear.lineTo(cx + r * 0.13f, cy - r * 0.72f)
        spear.lineTo(cx, cy - r * 0.54f)
        spear.lineTo(cx - r * 0.13f, cy - r * 0.72f)
        spear.close()
        c.drawPath(spear, spearPaint)
        val y1 = cy - r * 0.52f
        c.drawLine(cx, y1, cx - r * 0.16f, y1 - r * 0.10f, strokePaint)
        c.drawLine(cx, y1, cx + r * 0.16f, y1 - r * 0.10f, strokePaint)
        c.restore()
    }
    return bmp
}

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

private fun bakeSakuraPetal(size: Int, isLight: Boolean, variant: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.5f
    val r = size * 0.40f

    val path = AndroidPath().apply {
        moveTo(cx, cy + r * 0.92f)
        cubicTo(
            cx + r * 0.72f, cy + r * 0.46f,
            cx + r * 0.88f, cy - r * 0.42f,
            cx + r * 0.24f, cy - r * 0.94f,
        )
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

private fun bakeMapleLeaf(size: Int, variant: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size * 0.5f
    val cy = size * 0.52f
    val r = size * 0.42f

    val leaf = AndroidPath().apply {
        moveTo(cx, cy + r * 0.34f)
        lineTo(cx + r * 0.56f, cy + r * 0.42f)
        lineTo(cx + r * 0.42f, cy + r * 0.16f)
        lineTo(cx + r * 0.94f, cy - r * 0.06f)
        lineTo(cx + r * 0.68f, cy - r * 0.20f)
        lineTo(cx + r * 0.78f, cy - r * 0.34f)
        lineTo(cx + r * 0.36f, cy - r * 0.26f)
        lineTo(cx + r * 0.28f, cy - r * 0.62f)
        lineTo(cx + r * 0.14f, cy - r * 0.54f)
        lineTo(cx, cy - r * 0.98f)
        lineTo(cx - r * 0.14f, cy - r * 0.54f)
        lineTo(cx - r * 0.28f, cy - r * 0.62f)
        lineTo(cx - r * 0.36f, cy - r * 0.26f)
        lineTo(cx - r * 0.78f, cy - r * 0.34f)
        lineTo(cx - r * 0.68f, cy - r * 0.20f)
        lineTo(cx - r * 0.94f, cy - r * 0.06f)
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

private fun bakeMeteorStreak(w: Int, h: Int, isLight: Boolean): Bitmap {
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cy = h * 0.5f
    val headX = w * 0.88f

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
