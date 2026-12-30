package dev.livelydesk.ferric.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.PowerManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import dev.livelydesk.ferric.ui.theme.FerricEaseOut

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

/**
 * Exact vertical Y coordinate along the top perimeter of a rounded rectangle (or circle when
 * `2 * cornerRadius >= min(width, height)`). Keeps snow, petals, leaves, and droplets physically
 * seated on curved pill shoulders and circular buttons instead of floating flat off the edges.
 */
internal fun ledgeSurfaceY(
    x: Float,
    left: Float,
    right: Float,
    top: Float,
    cornerRadius: Float,
): Float {
    val r = cornerRadius.coerceAtLeast(0f)
    if (r <= 0.5f) return top
    val leftArcEnd = left + r
    val rightArcStart = right - r
    return when {
        x < leftArcEnd -> {
            val dx = (leftArcEnd - x).coerceIn(0f, r)
            top + r - sqrt((r * r - dx * dx).coerceAtLeast(0f))
        }
        x > rightArcStart -> {
            val dx = (x - rightArcStart).coerceIn(0f, r)
            top + r - sqrt((r * r - dx * dx).coerceAtLeast(0f))
        }
        else -> top
    }
}

private const val LEDGE_BINS = 24
private const val MAX_LEDGE_BIN = 1.45f
private const val MAX_BURST_PARTICLES = 32

/**
 * Non-snapshot, zero-recomposition holder for live UI surface top rims where snow, cherry petals,
 * maple leaves, rain droplets, stardust, and fireflies can physically land, progressively pile up
 * thicker over time, and scatter into sprite bursts when tapped or rubbed.
 */
class SeasonalLedgeRegistry(
    private val initialFill: Float = 0.62f,
) {
    internal class LedgeState(val id: String, seedFill: Float) {
        var leftRootPx: Float = 0f
        var topRootPx: Float = 0f
        var rightRootPx: Float = 0f
        var heightRootPx: Float = 0f
        var cornerRadiusPx: Float = 0f
        var visible: Boolean = false
        var visAlpha: Float = 0f
        var xOffsetProvider: (() -> Float)? = null
        var yOffsetProvider: (() -> Float)? = null
        var alphaProvider: (() -> Float)? = null
        var ownerToken: Any? = null
        var snowBinsDirty: Boolean = true
        var snowBinsDelta: Float = 0f
        val snowCacheBmps = arrayOfNulls<Bitmap>(2)
        val snowCacheCanvases = arrayOfNulls<AndroidCanvas>(2)
        var snowCacheSlot: Int = 0
        var snowCacheW: Int = 0
        var snowCacheH: Int = 0
        var snowCachePadX: Int = 0
        var snowCachePadTop: Int = 0
        var snowCacheCornerBucket: Int = -1
        var snowCacheLight: Boolean = false
        var snowCacheIntensityBucket: Int = -1
        var snowLastW: Float = 0f
        var snowStableFrames: Int = 0
        val bins = FloatArray(LEDGE_BINS) { idx ->
            val u = idx.toFloat() / (LEDGE_BINS - 1).toFloat()
            (seedFill + 0.14f * sin(u * PI.toFloat() * 3.0f + id.hashCode() * 0.7f))
                .coerceIn(0.32f, MAX_LEDGE_BIN)
        }

        fun effectiveLeftRootPx(): Float = leftRootPx + (xOffsetProvider?.invoke() ?: 0f)

        fun effectiveRightRootPx(): Float = rightRootPx + (xOffsetProvider?.invoke() ?: 0f)

        fun effectiveTopRootPx(): Float = topRootPx + (yOffsetProvider?.invoke() ?: 0f)

        fun effectiveAlpha(): Float = (visAlpha * (alphaProvider?.invoke() ?: 1f)).coerceIn(0f, 1f)

        fun effectiveCornerPx(): Float {
            val w = (rightRootPx - leftRootPx).coerceAtLeast(0f)
            val h = if (heightRootPx > 1f) heightRootPx else w
            return min(cornerRadiusPx, min(w, h) * 0.5f).coerceAtLeast(0f)
        }
    }

    internal val ledges = ArrayList<LedgeState>(8)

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
        heightRootPx: Float,
        cornerRadiusPx: Float,
        isVisible: Boolean,
        xOffsetProvider: (() -> Float)? = null,
        yOffsetProvider: (() -> Float)? = null,
        alphaProvider: (() -> Float)? = null,
        ownerToken: Any? = null,
    ) {
        val w = rightRootPx - leftRootPx
        val entry = findOrCreate(id)
        val nowVisible = isVisible && w > 24f && topRootPx > 0f
        entry.leftRootPx = leftRootPx
        entry.topRootPx = topRootPx
        entry.rightRootPx = rightRootPx
        entry.heightRootPx = heightRootPx
        entry.cornerRadiusPx = cornerRadiusPx
        entry.xOffsetProvider = xOffsetProvider
        entry.yOffsetProvider = yOffsetProvider
        entry.alphaProvider = alphaProvider
        if (ownerToken != null) {
            entry.ownerToken = ownerToken
        }
        entry.visible = nowVisible
        if (!nowVisible) {
            entry.visAlpha = 0f
        }
    }

    internal fun setHidden(id: String, ownerToken: Any? = null) {
        for (i in 0 until ledges.size) {
            val l = ledges[i]
            if (l.id == id) {
                if (ownerToken != null && l.ownerToken !== ownerToken) return
                l.visible = false
                l.visAlpha = 0f
                l.xOffsetProvider = null
                l.yOffsetProvider = null
                l.alphaProvider = null
                l.ownerToken = null
                return
            }
        }
    }

    internal fun resetAccumulation() {
        for (i in 0 until ledges.size) {
            val l = ledges[i]
            for (b in 0 until LEDGE_BINS) {
                val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
                l.bins[b] = (initialFill + 0.14f * sin(u * PI.toFloat() * 3.0f + i * 1.9f))
                    .coerceIn(0.32f, MAX_LEDGE_BIN)
            }
            l.snowBinsDirty = true
            l.snowBinsDelta = 0f
        }
        for (i in 0 until MAX_BURST_PARTICLES) {
            burstLife[i] = 0f
        }
    }

    /** Releases offscreen snow accumulation bitmaps safely under memory pressure (re-baked lazily). */
    fun releaseCaches() {
        for (l in ledges) {
            l.snowCacheBmps[0] = null
            l.snowCacheBmps[1] = null
            l.snowCacheCanvases[0] = null
            l.snowCacheCanvases[1] = null
            l.snowCacheW = 0
            l.snowCacheH = 0
            l.snowBinsDirty = true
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
        ledge.snowBinsDelta += amount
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
        val effLeft = ledge.effectiveLeftRootPx()
        val effRight = ledge.effectiveRightRootPx()
        val w = (effRight - effLeft).coerceAtLeast(1f)
        val u = ((touchRootX - effLeft) / w).coerceIn(0f, 1f)
        val center = (u * (LEDGE_BINS - 1)).roundToInt()
        for (d in -4..4) {
            val idx = center + d
            if (idx in 0 until LEDGE_BINS) {
                val falloff = 1f - abs(d) / 4.6f
                ledge.bins[idx] = (ledge.bins[idx] * (1f - 0.56f * falloff)).coerceAtLeast(0.24f)
            }
        }
        ledge.snowBinsDirty = true
        ledge.snowBinsDelta = 0f
        val baseSeed = touchRootX.toInt() xor (System.nanoTime().toInt() and 0xFFFF)
        val n = count.coerceIn(3, 10)
        val effTop = ledge.effectiveTopRootPx()
        val effCorner = ledge.effectiveCornerPx()
        for (k in 0 until n) {
            val bx = (touchRootX + (k - n / 2) * 6f).coerceIn(effLeft + 4f, effRight - 4f)
            val surfY = ledgeSurfaceY(bx, effLeft, effRight, effTop, effCorner)
            val angle = -PI.toFloat() * (0.14f + 0.72f * (k / (n - 1).coerceAtLeast(1).toFloat()))
            val spd = 68f + ((baseSeed + k * 41) and 0x3F).toFloat() * 1.8f
            spawnBurst(
                rootX = bx,
                rootY = surfY - 2f,
                vx = cos(angle) * spd,
                vy = sin(angle) * spd - 30f,
                maxLifeSec = 0.58f + (k % 3) * 0.14f,
                sizeFactor = 0.80f + (k % 3) * 0.22f,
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

    internal fun stepAmbientBuildup(dt: Float, allowedLedgeIds: Set<String>?) {
        // Progressive accumulation so snowdrifts, petal beds, and autumn leaf piles grow visibly
        // thicker the longer the seasonal effect runs, and recover naturally after brushing.
        // Hidden or disallowed ledges clear immediately so closed cards/tabs never leave ghost snow.
        val rate = dt * 0.036f
        val fadeInSpeed = (dt * 8.0f).coerceIn(0f, 1f)
        for (i in 0 until ledges.size) {
            val l = ledges[i]
            val active = l.visible && (allowedLedgeIds == null || l.id in allowedLedgeIds)
            if (!active) {
                l.visAlpha = 0f
                continue
            }
            l.visAlpha = (l.visAlpha + (1f - l.visAlpha) * fadeInSpeed).coerceIn(0f, 1f)
            var grew = false
            for (b in 0 until LEDGE_BINS) {
                if (l.bins[b] < MAX_LEDGE_BIN) {
                    l.bins[b] = (l.bins[b] + rate).coerceAtMost(MAX_LEDGE_BIN)
                    grew = true
                }
            }
            if (grew) {
                l.snowBinsDelta += rate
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
    xOffsetProvider: (() -> Float)? = null,
    yOffsetProvider: (() -> Float)? = null,
    alphaProvider: (() -> Float)? = null,
): Modifier = composed {
    val registry = LocalSeasonalLedges.current ?: return@composed this
    val density = LocalDensity.current
    val cornerPx = with(density) { cornerRadius.toPx() }
    val minTopPx = with(density) { minTopDp.toPx() }
    val latestOriginX = remember { floatArrayOf(0f) }
    val ownerToken = remember { Any() }
    val latestXOffset by rememberUpdatedState(xOffsetProvider)
    val latestYOffset by rememberUpdatedState(yOffsetProvider)
    val latestAlpha by rememberUpdatedState(alphaProvider)

    DisposableEffect(registry, id, ownerToken) {
        onDispose { registry.setHidden(id, ownerToken) }
    }

    this
        .onGloballyPositioned { coords ->
            if (!coords.isAttached) {
                registry.setHidden(id, ownerToken)
                return@onGloballyPositioned
            }
            val pos = coords.positionInRoot()
            val vis = coords.boundsInRoot()
            val widthPx = coords.size.width.toFloat()
            val heightPx = coords.size.height.toFloat()
            val topUnclipped = pos.y >= vis.top - 3f && vis.height > 12f && pos.y >= minTopPx
            latestOriginX[0] = pos.x
            registry.updateBounds(
                id = id,
                leftRootPx = pos.x,
                topRootPx = pos.y,
                rightRootPx = pos.x + widthPx,
                heightRootPx = heightPx,
                cornerRadiusPx = cornerPx,
                isVisible = topUnclipped,
                xOffsetProvider = latestXOffset,
                yOffsetProvider = latestYOffset,
                alphaProvider = latestAlpha,
                ownerToken = ownerToken,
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
                    val rootX = latestOriginX[0] + (latestXOffset?.invoke() ?: 0f) + change.position.x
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
    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val accentArgb = accentColor.toArgb()
    // Keep bokeh sprites neutral white and tint dynamically at draw time so adaptive album-art
    // color animations never churn/reallocate 128x128 Bitmaps on every frame.
    val spriteSet = remember(resolved, isLightSurface) {
        buildSeasonalSpriteSet(resolved, isLightSurface)
    }
    val bokehAccentFilter = remember(accentArgb) {
        PorterDuffColorFilter(accentArgb or (0xFF shl 24), PorterDuff.Mode.SRC_IN)
    }
    val bokehWarmFilter = remember(isLightSurface) {
        PorterDuffColorFilter(
            if (isLightSurface) 0xFF5D7EA8.toInt() else 0xFFFFE9CF.toInt(),
            PorterDuff.Mode.SRC_IN,
        )
    }
    val bokehCoolFilter = remember(isLightSurface) {
        PorterDuffColorFilter(
            if (isLightSurface) 0xFF8C6BB1.toInt() else 0xFFC7E4FF.toInt(),
            PorterDuff.Mode.SRC_IN,
        )
    }
    val bokehFilters = remember(bokehAccentFilter, bokehWarmFilter, bokehCoolFilter) {
        arrayOf(bokehAccentFilter, bokehWarmFilter, bokehCoolFilter)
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
    val ledgeCrestPath = remember { AndroidPath() }
    val ledgeAoPath = remember { AndroidPath() }
    val snowShaderMatrix = remember { Matrix() }
    val snowDstRect = remember { RectF() }
    val snowXs = remember { FloatArray(LEDGE_BINS) }
    val snowBaseYs = remember { FloatArray(LEDGE_BINS) }
    val snowTopYs = remember { FloatArray(LEDGE_BINS) }
    val snowBotYs = remember { FloatArray(LEDGE_BINS) }
    val snowBodyShader = remember(isLightSurface) {
        LinearGradient(
            0f,
            0f,
            0f,
            1f,
            if (isLightSurface) {
                intArrayOf(
                    argb(0.92f, 255, 255, 255),
                    argb(0.86f, 232, 242, 254),
                    argb(0.62f, 178, 206, 238),
                    argb(0.12f, 146, 178, 218),
                )
            } else {
                intArrayOf(
                    argb(0.94f, 255, 255, 255),
                    argb(0.88f, 236, 246, 255),
                    argb(0.68f, 184, 214, 246),
                    argb(0.16f, 144, 184, 232),
                )
            },
            floatArrayOf(0f, 0.42f, 0.78f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    val densityPx = LocalDensity.current.density
    val snowBodyPaint = remember(isLightSurface, densityPx) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.FILL
            shader = snowBodyShader
            maskFilter = BlurMaskFilter(0.85f * densityPx, BlurMaskFilter.Blur.NORMAL)
        }
    }
    val snowContactAoPaint = remember(isLightSurface, densityPx) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.FILL
            color = if (isLightSurface) argb(0.20f, 44, 68, 108) else argb(0.32f, 8, 16, 32)
            maskFilter = BlurMaskFilter(2.2f * densityPx, BlurMaskFilter.Blur.NORMAL)
        }
    }
    val snowCrestPaint = remember(densityPx) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
            strokeCap = AndroidPaint.Cap.ROUND
            strokeJoin = AndroidPaint.Join.ROUND
            strokeWidth = 1.0f * densityPx
            color = argb(0.56f, 255, 255, 255)
            maskFilter = BlurMaskFilter(0.55f * densityPx, BlurMaskFilter.Blur.NORMAL)
        }
    }
    val overlayVisibility by animateFloatAsState(
        targetValue = if (paused) 0f else 1f,
        animationSpec = tween(durationMillis = 220, easing = FerricEaseOut),
        label = "seasonal_overlay_alpha",
    )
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
                val dtNanos = (now - lastNanos).coerceIn(1_000_000L, 33_333_333L)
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
                    ledgeRegistry.stepAmbientBuildup(dt, latestAllowedLedges)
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
            .graphicsLayer()
            .onGloballyPositioned { coords ->
                val p = coords.positionInRoot()
                overlayRootPos[0] = p.x
                overlayRootPos[1] = p.y
                overlayRootPos[2] = coords.size.width.toFloat()
                overlayRootPos[3] = coords.size.height.toFloat()
            },
    ) {
        val effIntensity = clampedIntensity * overlayVisibility
        if (effIntensity <= 0.008f) return@Canvas
        // Observe tick strictly inside draw scope -> zero recomposition overhead
        val tick = frameTick.longValue
        if (tick < 0L) return@Canvas
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val t = elapsedState[0]
        when (resolved) {
            "snow" -> drawSnow(pool, activeCount, w, h, t, effIntensity, spriteSet, drawMatrix, drawPaint)
            "sakura" -> drawSakura(pool, activeCount, w, h, t, effIntensity, spriteSet, drawMatrix, drawPaint)
            "autumn_maple" -> drawMaple(pool, activeCount, w, h, t, effIntensity, spriteSet, drawMatrix, drawPaint)
            "shooting_stars" -> drawShootingStars(pool, activeCount, w, h, t, effIntensity, spriteSet, drawMatrix, drawPaint)
            "fireflies" -> drawFireflies(pool, activeCount, w, h, t, effIntensity, spriteSet, drawMatrix, drawPaint)
            "rain" -> drawRain(pool, activeCount, w, h, t, effIntensity, isLightSurface, spriteSet, drawMatrix, drawPaint, ripplePaint)
            "bokeh" -> drawBokeh(
                pool,
                activeCount,
                w,
                h,
                t,
                effIntensity,
                spriteSet,
                bokehAccentFilter,
                bokehWarmFilter,
                bokehCoolFilter,
                drawMatrix,
                drawPaint,
            )
        }
        if (ledgeRegistry != null) {
            drawSeasonalLedges(
                effect = resolved,
                registry = ledgeRegistry,
                allowedLedgeIds = latestAllowedLedges,
                originX = overlayRootPos[0],
                originY = overlayRootPos[1],
                clipTopPx = (statusBarTopPx - overlayRootPos[1]).coerceAtLeast(0f),
                t = t,
                intensity = effIntensity,
                isLight = isLightSurface,
                accentArgb = accentArgb,
                sprites = spriteSet,
                bokehFilters = bokehFilters,
                matrix = drawMatrix,
                paint = drawPaint,
                fillPaint = ledgeFillPaint,
                shadowPaint = ledgeShadowPaint,
                path = ledgePath,
                crestPath = ledgeCrestPath,
                aoPath = ledgeAoPath,
                snowBodyShader = snowBodyShader,
                snowShaderMatrix = snowShaderMatrix,
                snowBodyPaint = snowBodyPaint,
                snowContactAoPaint = snowContactAoPaint,
                snowCrestPaint = snowCrestPaint,
                snowDstRect = snowDstRect,
                xsBuf = snowXs,
                baseYsBuf = snowBaseYs,
                topYsBuf = snowTopYs,
                botYsBuf = snowBotYs,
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
            if (pool.depth[i] > 0.30f) {
                val sheetTopRootY = ledges.ledges.firstOrNull {
                    it.id == "sheet_card" &&
                        it.visible &&
                        (allowedLedgeIds == null || it.id in allowedLedgeIds) &&
                        it.effectiveAlpha() > 0.05f
                }?.effectiveTopRootPx()
                for (lIdx in 0 until ledges.ledges.size) {
                    val ledge = ledges.ledges[lIdx]
                    if (!ledge.visible) continue
                    if (allowedLedgeIds != null && ledge.id !in allowedLedgeIds) continue
                    if (ledge.effectiveAlpha() <= 0.05f) continue
                    val effTop = ledge.effectiveTopRootPx()
                    if (sheetTopRootY != null && ledge.id != "sheet_card" && effTop >= sheetTopRootY - 6f) {
                        continue
                    }
                    val effCorner = ledge.effectiveCornerPx()
                    val inset = effCorner * 0.34f
                    val effLeft = ledge.effectiveLeftRootPx()
                    val effRight = ledge.effectiveRightRootPx()
                    if (curRootX < effLeft + inset || curRootX > effRight - inset) continue
                    val surfY = ledgeSurfaceY(curRootX, effLeft, effRight, effTop, effCorner)
                    if (prevRootY <= surfY + 3f && curRootY >= surfY - 1f) {
                        val w = (effRight - effLeft).coerceAtLeast(1f)
                        val u = (curRootX - effLeft) / w
                        if (effect == "rain") {
                            ledges.addDeposit(ledge, u, 0.08f)
                            val vx = (pool.variant[i] - 0.5f) * 125f
                            ledges.spawnBurst(
                                rootX = curRootX,
                                rootY = surfY - 1f,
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
                            ledges.addDeposit(ledge, u, 0.042f)
                        }
                        break
                    }
                }
            }
        }
    }
}

private fun buildCurvedRimPath(
    path: AndroidPath,
    startX: Float,
    span: Float,
    left: Float,
    right: Float,
    top: Float,
    corner: Float,
    yOffset: Float,
) {
    path.reset()
    val steps = 16
    for (s in 0..steps) {
        val u = s.toFloat() / steps.toFloat()
        val x = startX + u * span
        val y = ledgeSurfaceY(x, left, right, top, corner) + yOffset
        if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
}

private fun DrawScope.drawSeasonalLedges(
    effect: String,
    registry: SeasonalLedgeRegistry,
    allowedLedgeIds: Set<String>?,
    originX: Float,
    originY: Float,
    clipTopPx: Float,
    t: Float,
    intensity: Float,
    isLight: Boolean,
    accentArgb: Int,
    sprites: SeasonalSpriteSet,
    bokehFilters: Array<PorterDuffColorFilter>,
    matrix: Matrix,
    paint: AndroidPaint,
    fillPaint: AndroidPaint,
    shadowPaint: AndroidPaint,
    path: AndroidPath,
    crestPath: AndroidPath,
    aoPath: AndroidPath,
    snowBodyShader: LinearGradient,
    snowShaderMatrix: Matrix,
    snowBodyPaint: AndroidPaint,
    snowContactAoPaint: AndroidPaint,
    snowCrestPaint: AndroidPaint,
    snowDstRect: RectF,
    xsBuf: FloatArray,
    baseYsBuf: FloatArray,
    topYsBuf: FloatArray,
    botYsBuf: FloatArray,
) {
    val canvas = drawContext.canvas.nativeCanvas
    val baseAlphaScale = intensity.coerceIn(0f, 1f)
    val saveCount = canvas.save()
    canvas.clipRect(0f, clipTopPx.coerceAtLeast(0f), size.width, size.height)
    try {

    val sheetTopLocalY = registry.ledges.firstOrNull {
        it.id == "sheet_card" &&
            it.visible &&
            (allowedLedgeIds == null || it.id in allowedLedgeIds) &&
            it.effectiveAlpha() > 0.05f
    }?.let { it.effectiveTopRootPx() - originY }

    for (lIdx in 0 until registry.ledges.size) {
        val ledge = registry.ledges[lIdx]
        if (!ledge.visible) continue
        if (allowedLedgeIds != null && ledge.id !in allowedLedgeIds) continue
        val visAlpha = ledge.effectiveAlpha()
        if (visAlpha <= 0.01f) continue
        val left = ledge.effectiveLeftRootPx() - originX
        val right = ledge.effectiveRightRootPx() - originX
        val top = ledge.effectiveTopRootPx() - originY
        // Keep background snowdrifts above an open bottom sheet intact while hiding only ledges
        // physically covered beneath the sheet body (e.g. mini_player / nav_pill).
        if (sheetTopLocalY != null && ledge.id != "sheet_card" && top >= sheetTopLocalY - 6f) {
            continue
        }
        val w = right - left
        if (w < 24f || top < -24f || top > size.height + 24f) continue
        val trueCorner = ledge.effectiveCornerPx()
        // Keep snow/petals within natural ~41° angle of repose on rounded shoulders so edges
        // hug the true circular arc and melt smoothly into the glass rim without floating.
        val inset = trueCorner * 0.34f
        val startX = left + inset
        val endX = right - inset
        val span = (endX - startX).coerceAtLeast(10f)
        val alphaScale = baseAlphaScale * visAlpha

        when (effect) {
            "snow" -> {
                val widthScale = (span / (115f * density)).coerceIn(0.54f, 1.0f)
                val unitH = (4.3f * density) * widthScale * (0.72f + 0.28f * baseAlphaScale)
                val padX = ceil(4f * density).toInt().coerceAtLeast(4)
                val padTop = ceil(12f * density).toInt().coerceAtLeast(8)
                val padBot = ceil(trueCorner * 0.28f + 11f * density).toInt().coerceAtLeast(10)
                val bmpW = ceil(w + padX * 2f).toInt().coerceIn(8, 2200)
                val bmpH = (padTop + padBot).coerceIn(16, 280)
                val cornerBucket = (trueCorner * 2f).roundToInt()
                val intensityBucket = (baseAlphaScale * 20f).roundToInt()

                val activeBmp = ledge.snowCacheBmps[ledge.snowCacheSlot]
                if (abs(w - ledge.snowLastW) > 1.5f) {
                    ledge.snowLastW = w
                    ledge.snowStableFrames = 0
                } else if (ledge.snowStableFrames < 4) {
                    ledge.snowStableFrames++
                }
                val isActivelyResizing = ledge.snowStableFrames < 4 && activeBmp != null
                val needsRebake = !isActivelyResizing && (
                    activeBmp == null ||
                        ledge.snowCacheW != bmpW ||
                        ledge.snowCacheH != bmpH ||
                        ledge.snowCacheCornerBucket != cornerBucket ||
                        ledge.snowCacheLight != isLight ||
                        ledge.snowCacheIntensityBucket != intensityBucket ||
                        ledge.snowBinsDirty ||
                        ledge.snowBinsDelta >= 0.045f
                    )

                if (needsRebake) {
                    val nextSlot = (ledge.snowCacheSlot + 1) and 1
                    val existing = ledge.snowCacheBmps[nextSlot]
                    val targetBmp = if (existing != null && existing.width == bmpW && existing.height == bmpH) {
                        existing.also { it.eraseColor(0) }
                    } else {
                        Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888).also {
                            ledge.snowCacheBmps[nextSlot] = it
                            ledge.snowCacheCanvases[nextSlot] = AndroidCanvas(it)
                        }
                    }
                    val offCanvas = ledge.snowCacheCanvases[nextSlot]
                        ?: AndroidCanvas(targetBmp).also { ledge.snowCacheCanvases[nextSlot] = it }
                    ledge.snowCacheSlot = nextSlot
                    ledge.snowCacheW = bmpW
                    ledge.snowCacheH = bmpH
                    ledge.snowCachePadX = padX
                    ledge.snowCachePadTop = padTop
                    ledge.snowCacheCornerBucket = cornerBucket
                    ledge.snowCacheLight = isLight
                    ledge.snowCacheIntensityBucket = intensityBucket
                    ledge.snowBinsDirty = false
                    ledge.snowBinsDelta = 0f

                    val localLeft = padX.toFloat()
                    val localRight = localLeft + w
                    val localStartX = localLeft + inset
                    val localTop = padTop.toFloat()
                    var minTopY = Float.POSITIVE_INFINITY
                    var maxBotY = Float.NEGATIVE_INFINITY
                    for (b in 0 until LEDGE_BINS) {
                        val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
                        val x = localStartX + u * span
                        val baseY = ledgeSurfaceY(x, localLeft, localRight, localTop, trueCorner)
                        val edgeTaper = seasonalEdgeTaper(u, 1.15f)
                        val wave = 0.78f + 0.14f * sin(u * 10.5f + lIdx * 2.1f) + 0.08f * cos(u * 21.0f - lIdx * 1.4f)
                        val hPx = ledge.bins[b] * unitH * edgeTaper * wave
                        val lobe = 0.5f + 0.5f * sin(u * 15.5f + lIdx * 1.7f)
                        val drapePx = (1.1f + 1.4f * lobe) * density * widthScale * edgeTaper * min(ledge.bins[b], 1.25f)
                        val ty = baseY - hPx
                        val by = baseY + drapePx
                        xsBuf[b] = x
                        baseYsBuf[b] = baseY
                        topYsBuf[b] = ty
                        botYsBuf[b] = by
                        if (ty < minTopY) minTopY = ty
                        if (by > maxBotY) maxBotY = by
                    }

                    // Pass 1: Soft contact ambient occlusion anchored strictly onto the glass top rim
                    aoPath.reset()
                    aoPath.moveTo(xsBuf[0], baseYsBuf[0])
                    for (b in 1 until LEDGE_BINS) {
                        val mx = (xsBuf[b - 1] + xsBuf[b]) * 0.5f
                        val my = (baseYsBuf[b - 1] + baseYsBuf[b]) * 0.5f
                        aoPath.quadTo(xsBuf[b - 1], baseYsBuf[b - 1], mx, my)
                    }
                    aoPath.lineTo(xsBuf[LEDGE_BINS - 1], baseYsBuf[LEDGE_BINS - 1])
                    for (b in LEDGE_BINS - 1 downTo 0) {
                        val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
                        val aoY = botYsBuf[b] + 2.0f * density * widthScale * seasonalEdgeTaper(u, 1.15f)
                        if (b == LEDGE_BINS - 1) {
                            aoPath.lineTo(xsBuf[b], aoY)
                        } else {
                            val nu = (b + 1).toFloat() / (LEDGE_BINS - 1).toFloat()
                            val prevAoY = botYsBuf[b + 1] + 2.0f * density * widthScale * seasonalEdgeTaper(nu, 1.15f)
                            aoPath.quadTo(xsBuf[b + 1], prevAoY, (xsBuf[b + 1] + xsBuf[b]) * 0.5f, (prevAoY + aoY) * 0.5f)
                        }
                    }
                    aoPath.close()
                    snowContactAoPaint.alpha = ((if (isLight) 0.20f else 0.34f) * baseAlphaScale * 255f).roundToInt().coerceIn(0, 255)
                    offCanvas.drawPath(aoPath, snowContactAoPaint)

                    // Pass 2: Volumetric 3D frost-shaded snow pillow wrapping smoothly along curved shoulders
                    path.reset()
                    path.moveTo(xsBuf[0], baseYsBuf[0])
                    for (b in 1 until LEDGE_BINS) {
                        val mx = (xsBuf[b - 1] + xsBuf[b]) * 0.5f
                        val my = (topYsBuf[b - 1] + topYsBuf[b]) * 0.5f
                        path.quadTo(xsBuf[b - 1], topYsBuf[b - 1], mx, my)
                    }
                    path.lineTo(xsBuf[LEDGE_BINS - 1], baseYsBuf[LEDGE_BINS - 1])
                    for (b in LEDGE_BINS - 2 downTo 0) {
                        val mx = (xsBuf[b + 1] + xsBuf[b]) * 0.5f
                        val my = (botYsBuf[b + 1] + botYsBuf[b]) * 0.5f
                        path.quadTo(xsBuf[b + 1], botYsBuf[b + 1], mx, my)
                    }
                    path.lineTo(xsBuf[0], baseYsBuf[0])
                    path.close()

                    snowShaderMatrix.reset()
                    snowShaderMatrix.setScale(1f, (maxBotY - minTopY).coerceAtLeast(2f))
                    snowShaderMatrix.postTranslate(0f, minTopY)
                    snowBodyShader.setLocalMatrix(snowShaderMatrix)
                    snowBodyPaint.alpha = ((baseAlphaScale * 1.45f).coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                    offCanvas.drawPath(path, snowBodyPaint)

                    // Pass 3: Open sunlit top crest highlight ONLY (never outlines the bottom edge)
                    crestPath.reset()
                    for (b in 2 until LEDGE_BINS - 2) {
                        val u = b.toFloat() / (LEDGE_BINS - 1).toFloat()
                        val insetY = 0.65f * density * seasonalEdgeTaper(u, 1.15f)
                        val cx = xsBuf[b]
                        val cy = topYsBuf[b] + insetY
                        if (b == 2) {
                            crestPath.moveTo(cx, cy)
                        } else {
                            val pu = (b - 1).toFloat() / (LEDGE_BINS - 1).toFloat()
                            val py = topYsBuf[b - 1] + 0.65f * density * seasonalEdgeTaper(pu, 1.15f)
                            crestPath.quadTo(xsBuf[b - 1], py, (xsBuf[b - 1] + cx) * 0.5f, (py + cy) * 0.5f)
                        }
                    }
                    snowCrestPaint.alpha = (0.52f * baseAlphaScale * 255f).roundToInt().coerceIn(0, 255)
                    offCanvas.drawPath(crestPath, snowCrestPaint)
                }

                // Single GPU quad blit (0 BlurMaskFilter work per frame; scales cleanly during dock morph!)
                val cachedBmp = ledge.snowCacheBmps[ledge.snowCacheSlot]
                if (cachedBmp != null) {
                    paint.alpha = (visAlpha * 255f).roundToInt().coerceIn(0, 255)
                    if (ledge.snowCacheW == bmpW && ledge.snowCacheH == bmpH) {
                        canvas.drawBitmap(
                            cachedBmp,
                            left - ledge.snowCachePadX.toFloat(),
                            top - ledge.snowCachePadTop.toFloat(),
                            paint,
                        )
                    } else {
                        val dstLeft = left - padX.toFloat()
                        val dstTop = top - padTop.toFloat()
                        snowDstRect.set(dstLeft, dstTop, dstLeft + bmpW.toFloat(), dstTop + bmpH.toFloat())
                        canvas.drawBitmap(cachedBmp, null, snowDstRect, paint)
                    }
                }

                // Subtle micro frost sparkles embedded inside the snow crest
                fillPaint.style = AndroidPaint.Style.FILL
                fillPaint.color = argb(0.95f * alphaScale, 255, 255, 255)
                val sparkCount = if (span > 120f * density) 4 else 2
                for (g in 0 until sparkCount) {
                    val u = (g + 0.5f) / sparkCount.toFloat()
                    val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(2, LEDGE_BINS - 3)
                    val tw = max(0f, sin(t * 2.2f + g * 2.3f + lIdx))
                    val spark = tw * tw * tw
                    if (spark > 0.24f && ledge.bins[bin] > 0.35f) {
                        val sx = startX + u * span
                        val baseY = ledgeSurfaceY(sx, left, right, top, trueCorner)
                        val edgeTaper = seasonalEdgeTaper(u, 1.15f)
                        val wave = 0.78f + 0.14f * sin(u * 10.5f + lIdx * 2.1f) + 0.08f * cos(u * 21.0f - lIdx * 1.4f)
                        val hPx = ledge.bins[bin] * unitH * edgeTaper * wave
                        val sy = baseY - hPx * 0.72f
                        fillPaint.alpha = (spark * alphaScale * 215f).roundToInt().coerceIn(0, 255)
                        canvas.drawCircle(sx, sy, (0.9f + spark * 0.7f) * density, fillPaint)
                    }
                }
            }
            "sakura" -> {
                val list = sprites.sprites
                if (list.isNotEmpty()) {
                    val baseSlots = (span / (16f * density)).toInt().coerceIn(5, 20)
                    for (layer in 0..1) {
                        val slots = if (layer == 0) baseSlots else (baseSlots * 3) / 4
                        for (k in 0 until slots) {
                            val u = (k + 0.5f + layer * 0.22f) / slots.toFloat()
                            if (u <= 0.04f || u >= 0.96f) continue
                            val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                            val lvl = ledge.bins[bin]
                            val layerLvl = (lvl - layer * 0.40f).coerceAtLeast(0f)
                            if (layerLvl < 0.14f) continue
                            val edgeTaper = seasonalEdgeTaper(u, 0.55f)
                            val px = startX + u * span + sin(k * 2.7f + layer * 3.1f) * 3f * density
                            val surfY = ledgeSurfaceY(px, left, right, top, trueCorner)
                            val py = surfY - (0.6f + layer * 2.4f + min(layerLvl, 1.1f) * 2.2f) * density * edgeTaper
                            val bmp = list[(k + lIdx + layer) % list.size]
                            val targetPx = (11.5f + min(layerLvl, 1.1f) * 5.5f) * density
                            val sc = targetPx / bmp.width.toFloat()
                            val tiltDeg = ((k * 43 + lIdx * 19 + layer * 31) % 120 - 60).toFloat() + sin(t * 1.4f + k) * 3.5f
                            val petalAlpha = ((0.74f + 0.20f * alphaScale) * min(layerLvl * 1.6f, 1f) * visAlpha).coerceIn(0f, 0.94f)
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
                    val baseSlots = (span / (20f * density)).toInt().coerceIn(4, 16)
                    for (layer in 0..1) {
                        val slots = if (layer == 0) baseSlots else (baseSlots * 3) / 4
                        for (k in 0 until slots) {
                            val u = (k + 0.5f + layer * 0.25f) / slots.toFloat()
                            if (u <= 0.04f || u >= 0.96f) continue
                            val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                            val lvl = ledge.bins[bin]
                            val layerLvl = (lvl - layer * 0.40f).coerceAtLeast(0f)
                            if (layerLvl < 0.14f) continue
                            val edgeTaper = seasonalEdgeTaper(u, 0.55f)
                            val px = startX + u * span + sin(k * 3.1f + layer * 2.3f) * 3.5f * density
                            val surfY = ledgeSurfaceY(px, left, right, top, trueCorner)
                            val py = surfY - (0.8f + layer * 2.6f + min(layerLvl, 1.1f) * 2.4f) * density * edgeTaper
                            val bmp = list[(k + lIdx + layer) % list.size]
                            val targetPx = (14f + min(layerLvl, 1.1f) * 6.5f) * density
                            val sc = targetPx / bmp.width.toFloat()
                            val tiltDeg = ((k * 57 + lIdx * 23 + layer * 37) % 130 - 65).toFloat() + sin(t * 1.1f + k) * 2.5f
                            val leafAlpha = ((0.76f + 0.18f * alphaScale) * min(layerLvl * 1.6f, 1f) * visAlpha).coerceIn(0f, 0.94f)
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
                // Realistic thin glassy wet-meniscus rim (subtle refractive undertone + specular sheen)
                buildCurvedRimPath(path, startX, span, left, right, top, trueCorner, 1.2f * density)
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeCap = AndroidPaint.Cap.ROUND
                shadowPaint.strokeWidth = 1.6f * density
                shadowPaint.color = if (isLight) {
                    argb(0.14f * alphaScale, 32, 54, 88)
                } else {
                    argb(0.22f * alphaScale, 8, 16, 30)
                }
                canvas.drawPath(path, shadowPaint)

                buildCurvedRimPath(path, startX, span, left, right, top, trueCorner, 0.1f * density)
                shadowPaint.strokeWidth = 1.05f * density
                val shimmer = 0.72f + 0.28f * sin(t * 1.4f + lIdx * 1.9f)
                shadowPaint.color = if (isLight) {
                    argb(0.28f * shimmer * alphaScale, 72, 114, 170)
                } else {
                    argb(0.36f * shimmer * alphaScale, 214, 238, 255)
                }
                canvas.drawPath(path, shadowPaint)

                // Sparse physically-shaded transparent water droplets (clear body + Fresnel rim + crisp glint)
                val beads = (span / (38f * density)).toInt().coerceIn(3, 9)
                for (k in 0 until beads) {
                    val u = (k + 0.35f + 0.24f * sin(k * 2.9f + lIdx)) / beads.toFloat()
                    if (u <= 0.08f || u >= 0.92f) continue
                    val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                    val lvl = ledge.bins[bin]
                    if (lvl < 0.22f) continue
                    val bx = startX + u * span
                    val surfY = ledgeSurfaceY(bx, left, right, top, trueCorner)
                    val br = (1.5f + min(lvl, 1.2f) * 1.35f + 0.18f * sin(t * 1.8f + k)) * density
                    val rx = br * 1.32f
                    val ryTop = br * 0.76f
                    val ryBot = br * 0.38f

                    // 1) Refractive underside shadow crescent
                    fillPaint.style = AndroidPaint.Style.FILL
                    fillPaint.color = if (isLight) {
                        argb(0.18f * alphaScale, 26, 48, 82)
                    } else {
                        argb(0.26f * alphaScale, 6, 12, 24)
                    }
                    canvas.drawOval(bx - rx * 0.96f, surfY - ryTop * 0.25f, bx + rx * 0.96f, surfY + ryBot + 1.0f * density, fillPaint)

                    // 2) Nearly clear glassy water interior
                    fillPaint.color = if (isLight) {
                        argb(0.14f * alphaScale, 110, 154, 212)
                    } else {
                        argb(0.13f * alphaScale, 198, 230, 255)
                    }
                    canvas.drawOval(bx - rx, surfY - ryTop, bx + rx, surfY + ryBot, fillPaint)

                    // 3) Thin Fresnel optical glass rim
                    shadowPaint.style = AndroidPaint.Style.STROKE
                    shadowPaint.strokeWidth = 0.78f * density
                    shadowPaint.color = if (isLight) {
                        argb(0.40f * alphaScale, 76, 118, 174)
                    } else {
                        argb(0.52f * alphaScale, 224, 244, 255)
                    }
                    canvas.drawOval(bx - rx, surfY - ryTop, bx + rx, surfY + ryBot, shadowPaint)

                    // 4) Pinpoint specular highlight glint
                    fillPaint.color = argb(0.86f * alphaScale, 255, 255, 255)
                    canvas.drawCircle(bx - rx * 0.30f, surfY - ryTop * 0.36f, (br * 0.22f).coerceAtLeast(0.75f * density), fillPaint)
                }
            }
            "shooting_stars" -> {
                buildCurvedRimPath(path, startX, span, left, right, top, trueCorner, 0f)
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeCap = AndroidPaint.Cap.ROUND
                shadowPaint.strokeWidth = 1.6f * density
                shadowPaint.color = if (isLight) {
                    argb(0.42f * alphaScale, 76, 72, 150)
                } else {
                    argb(0.52f * alphaScale, 194, 224, 255)
                }
                canvas.drawPath(path, shadowPaint)
                val starList = sprites.sprites
                if (starList.isNotEmpty()) {
                    val count = (span / (42f * density)).toInt().coerceIn(3, 9)
                    for (k in 0 until count) {
                        val u = (k + 0.5f) / count.toFloat()
                        val bin = (u * (LEDGE_BINS - 1)).roundToInt().coerceIn(0, LEDGE_BINS - 1)
                        val lvl = ledge.bins[bin]
                        val tw = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * (1.5f + k * 0.4f) + k * 2.3f)).pow(2f)
                        val bmp = starList[k % starList.size]
                        val sx = startX + u * span
                        val surfY = ledgeSurfaceY(sx, left, right, top, trueCorner)
                        val sc = ((8.5f + min(lvl, 1.3f) * 3.0f + (k % 2) * 2.5f) * density) / bmp.width.toFloat()
                        blitSprite(
                            bmp = bmp,
                            cx = sx,
                            cy = surfY - (0.8f + (k % 2) * 1.4f) * density,
                            scaleX = sc,
                            scaleY = sc,
                            rotationDeg = 0f,
                            alpha = (0.82f * tw * alphaScale).coerceIn(0f, 0.94f),
                            matrix = matrix,
                            paint = paint,
                        )
                    }
                }
            }
            "fireflies" -> {
                buildCurvedRimPath(path, startX, span, left, right, top, trueCorner, 0f)
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeCap = AndroidPaint.Cap.ROUND
                shadowPaint.strokeWidth = 1.6f * density
                shadowPaint.color = argb(0.30f * alphaScale, 255, 200, 74)
                canvas.drawPath(path, shadowPaint)
                val ffList = sprites.sprites
                if (ffList.isNotEmpty()) {
                    val count = (span / (64f * density)).toInt().coerceIn(3, 7)
                    for (k in 0 until count) {
                        val u = ((k + 0.5f) / count.toFloat() + sin(t * 0.35f + k * 2.4f) * 0.04f).coerceIn(0.06f, 0.94f)
                        val wave = 0.5f + 0.5f * sin(t * (1.1f + k * 0.35f) + k * 3.1f)
                        val pulse = 0.22f + 0.78f * (wave * wave * wave)
                        val bmp = ffList[k % ffList.size]
                        val fx = startX + u * span
                        val surfY = ledgeSurfaceY(fx, left, right, top, trueCorner)
                        val sc = ((16f + (k % 3) * 3.5f) * density) / bmp.width.toFloat()
                        blitSprite(
                            bmp = bmp,
                            cx = fx,
                            cy = surfY - (2.2f + wave * 3.0f) * density,
                            scaleX = sc,
                            scaleY = sc,
                            rotationDeg = 0f,
                            alpha = (0.88f * pulse * alphaScale).coerceIn(0f, 0.96f),
                            matrix = matrix,
                            paint = paint,
                        )
                    }
                }
            }
            "bokeh" -> {
                buildCurvedRimPath(path, startX, span, left, right, top, trueCorner, 0f)
                shadowPaint.style = AndroidPaint.Style.STROKE
                shadowPaint.strokeCap = AndroidPaint.Cap.ROUND
                shadowPaint.strokeWidth = 2.0f * density
                shadowPaint.color = argbWithAlpha(accentArgb, 0.40f * alphaScale)
                canvas.drawPath(path, shadowPaint)
                val bList = sprites.sprites
                if (bList.isNotEmpty()) {
                    val count = (span / (52f * density)).toInt().coerceIn(3, 8)
                    for (k in 0 until count) {
                        val u = (k + 0.5f) / count.toFloat()
                        val bmp = bList[k % bList.size]
                        val breath = 0.85f + 0.15f * sin(t * 0.9f + k * 1.9f)
                        val bx = startX + u * span
                        val surfY = ledgeSurfaceY(bx, left, right, top, trueCorner)
                        val sc = ((14f + (k % 3) * 4.5f) * density * breath) / bmp.width.toFloat()
                        paint.colorFilter = bokehFilters[k % bokehFilters.size]
                        blitSprite(
                            bmp = bmp,
                            cx = bx,
                            cy = surfY - 1.8f * density,
                            scaleX = sc,
                            scaleY = sc,
                            rotationDeg = 0f,
                            alpha = (0.50f * alphaScale).coerceIn(0f, 0.72f),
                            matrix = matrix,
                            paint = paint,
                        )
                        paint.colorFilter = null
                    }
                }
            }
        }
    }
    } finally {
        canvas.restoreToCount(saveCount)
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
            if (effect == "bokeh" && bokehFilters.isNotEmpty()) {
                paint.colorFilter = bokehFilters[i % bokehFilters.size]
            }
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
            if (effect == "bokeh") {
                paint.colorFilter = null
            }
        } else {
            // Delicate translucent micro-mist raindrop splash
            val br = (0.95f + registry.burstSize[i] * 1.05f) * density * (0.45f + 0.55f * frac)
            val fade = frac * frac
            fillPaint.color = if (isLight) argb(0.34f * fade, 70, 114, 174) else argb(0.42f * fade, 214, 238, 255)
            canvas.drawCircle(bx, by, br, fillPaint)
            fillPaint.color = argb(0.76f * fade, 255, 255, 255)
            canvas.drawCircle(bx - br * 0.22f, by - br * 0.22f, br * 0.36f, fillPaint)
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
    val angleDeg = 11.5f
    for (i in 0 until count) {
        val d = pool.depth[i]
        val px = pool.x[i] * w
        val py = pool.y[i] * h
        val lenPx = (20f + d * 34f) * density
        val widthPx = (1.45f + d * 1.65f) * density
        val scX = widthPx / bmp.width.toFloat()
        val scY = lenPx / bmp.height.toFloat()
        val alpha = ((0.20f + d * 0.44f) * intensity).coerceIn(0f, 0.72f)
        blitSprite(bmp, px, py, scX, scY, angleDeg, alpha, matrix, paint)
    }

    // Realistic concentric double-ring water ripples + brief center impact spark near bottom
    val rippleRgb = if (isLight) 0x3E5E8C else 0xD4ECFF
    val canvas = drawContext.canvas.nativeCanvas
    for (r in 0 until 6) {
        val raw = t * (0.68f + (r % 3) * 0.11f) + r * 0.19f
        val life = raw % 1.0f
        if (life > 0.78f) continue
        val u = life / 0.78f
        val seed = raw.toInt() * 31 + r * 17
        val rx = (((seed * 73) and 0xFF) / 255f) * w * 0.88f + w * 0.06f
        val ry = h * (0.87f + (((seed * 29) and 0x3F) / 63f) * 0.105f)
        val radX = (3.5f + u * 19f) * density
        val radY = radX * 0.24f
        val fade = (1f - u) * (1f - u)
        val a1 = (fade * 0.34f * intensity * 255f).roundToInt().coerceIn(0, 255)
        if (a1 > 2) {
            ripplePaint.strokeWidth = (1.15f - 0.50f * u) * density
            ripplePaint.color = (a1 shl 24) or rippleRgb
            canvas.drawOval(rx - radX, ry - radY, rx + radX, ry + radY, ripplePaint)
        }
        if (u > 0.18f) {
            val rad2X = radX * 0.58f
            val rad2Y = rad2X * 0.24f
            val a2 = (fade * 0.20f * intensity * 255f).roundToInt().coerceIn(0, 255)
            if (a2 > 2) {
                ripplePaint.strokeWidth = 0.75f * density
                ripplePaint.color = (a2 shl 24) or rippleRgb
                canvas.drawOval(rx - rad2X, ry - rad2Y, rx + rad2X, ry + rad2Y, ripplePaint)
            }
        }
        if (u < 0.16f) {
            val sparkF = 1f - (u / 0.16f)
            val aS = (sparkF * 0.45f * intensity * 255f).roundToInt().coerceIn(0, 255)
            if (aS > 2) {
                ripplePaint.strokeWidth = 1.6f * density
                ripplePaint.color = (aS shl 24) or 0xFFFFFF
                canvas.drawPoint(rx, ry, ripplePaint)
            }
        }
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
    accentFilter: PorterDuffColorFilter,
    warmFilter: PorterDuffColorFilter,
    coolFilter: PorterDuffColorFilter,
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
        paint.colorFilter = when (i % 3) {
            0 -> accentFilter
            1 -> warmFilter
            else -> coolFilter
        }
        blitSprite(bmp, px, py, sc, sc, rot, alpha, matrix, paint)
    }
    paint.colorFilter = null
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
            bakeOpticalBokeh(128, 0xFFFFFFFF.toInt(), hexagonal = false),
            bakeOpticalBokeh(128, 0xFFFFFFFF.toInt(), hexagonal = true),
            bakeOpticalBokeh(128, 0xFFFFFFFF.toInt(), hexagonal = false),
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
