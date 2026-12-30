package dev.livelydesk.ferric.ui.theme

import android.graphics.BitmapShader
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.draw.drawBehind
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.draw.shadow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import dev.livelydesk.ferric.ui.components.reportSeasonalLedge
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Rendering fidelity tier for optical Liquid Glass:
 * - [HERO_LENS]: Single-pass 1:1 padded RenderEffect chain (`ColorFilter -> Blur -> AGSL Lens`)
 *   for convex optical refraction, chromatic dispersion, luminous frosted crystal veil, and
 *   45-degree additive specular rim highlights without intermediate blur buffers or tile flicker.
 * - [FROSTED_PANEL]: Zero-FBO translucent frosted crystal panel (crystal veil + diagonal
 *   sheen + grounded floor + specular rim) for cards, buttons, and chips inside scrollable feeds.
 */
enum class GlassTier {
    HERO_LENS,
    FROSTED_PANEL,
}

internal interface FerricBackdropObserver {
    fun onBackdropUpdated()
}

/**
 * Shared 1:1 hardware backdrop capture state for optical glass.
 * Records the underlying screen once into [graphicsLayer] and invalidates subscribed sibling
 * [HERO_LENS] nodes strictly when the source content actually redraws (zero overhead when idle).
 */
@Stable
class FerricBackdropState(
    val graphicsLayer: GraphicsLayer,
    val preBlurredLayer: GraphicsLayer? = null,
    val usesStaticShader: Boolean = false,
) {
    var rootOffset: Offset = Offset.Zero
    internal var sourceCoords: LayoutCoordinates? = null
    var hasRecorded by mutableStateOf(false)
    internal var recordedFlag: Boolean = false
    internal var firstRecordPending: Boolean = false
    var isRecordingSource: Boolean = false
    var isPreBlurred: Boolean = false
    internal var preBlurEffect: androidx.compose.ui.graphics.RenderEffect? = null
    internal var preBlurRadiusPx: Float = -1f
    var contentSize: IntSize = IntSize.Zero
    var version: Long = 0L
    @Volatile
    var staticBlurredShader: BitmapShader? = null
    var staticShaderSize: IntSize = IntSize.Zero
    internal var staticShaderVersion: Long = -1L
    internal var staticShaderRevision: Long = 0L
    internal val staticShaderReadyTick = MutableStateFlow(0L)
    internal var staticShaderConsumers: Int = 0
    internal var legacyBlurredBitmap by mutableStateOf<ImageBitmap?>(null)
    internal var legacyBlurredVersion: Long = -1L
    internal var legacyBlurConsumers: Int = 0
    internal var refreshTick by mutableIntStateOf(0)

    private val observers = LinkedHashSet<FerricBackdropObserver>()
    private var notifyingObservers: Boolean = false
    private var postNotifyScheduled: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val postNotifyRunnable = Runnable {
        postNotifyScheduled = false
        dispatchObservers()
    }

    fun requestRefresh() {
        refreshTick++
    }

    /**
     * Drops cached software/shader bitmaps safely without synchronously recycling any Bitmap that
     * HWUI RenderThread may still reference in the active frame. ART GC reclaims them once released.
     */
    fun releaseCaches() {
        staticBlurredShader = null
        staticShaderVersion = -1L
        staticShaderSize = IntSize.Zero
        legacyBlurredBitmap = null
        legacyBlurredVersion = -1L
        preBlurEffect = null
        preBlurRadiusPx = -1f
        isPreBlurred = false
        staticShaderRevision++
    }

    internal fun attachObserver(observer: FerricBackdropObserver) {
        observers.add(observer)
    }

    internal fun detachObserver(observer: FerricBackdropObserver) {
        observers.remove(observer)
    }

    private fun dispatchObservers() {
        if (notifyingObservers || observers.isEmpty()) return
        notifyingObservers = true
        try {
            val iterator = observers.iterator()
            while (iterator.hasNext()) {
                iterator.next().onBackdropUpdated()
            }
        } finally {
            notifyingObservers = false
        }
    }

    internal fun notifyObservers(scheduleDeferred: Boolean = false) {
        dispatchObservers()
        if (scheduleDeferred && !postNotifyScheduled && observers.isNotEmpty()) {
            postNotifyScheduled = true
            mainHandler.post(postNotifyRunnable)
        }
    }
}

val LocalBackdropState = compositionLocalOf<FerricBackdropState?> { null }

@Composable
fun rememberFerricBackdropState(preBlur: Boolean = false): FerricBackdropState {
    val rawLayer = rememberGraphicsLayer()
    val useStaticShader = preBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val preLayer = if (useStaticShader) rememberGraphicsLayer() else null
    return remember(rawLayer, preLayer, useStaticShader) {
        FerricBackdropState(
            graphicsLayer = rawLayer,
            preBlurredLayer = preLayer,
            usesStaticShader = useStaticShader,
        )
    }
}

private class FerricBackdropTargetNode(
    var backdrop: FerricBackdropState?,
    var cache: GlassCache,
    var trackPosition: Boolean,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode, FerricBackdropObserver {
    private var subscribedTo: FerricBackdropState? = null
    private var lastDrawnVersion: Long = -1L
    private var lastDrawnShaderRev: Long = -1L

    override fun onAttach() {
        syncSubscription()
    }

    override fun onDetach() {
        subscribedTo?.detachObserver(this)
        subscribedTo = null
        lastDrawnVersion = -1L
        lastDrawnShaderRev = -1L
    }

    fun update(nextBackdrop: FerricBackdropState?, nextCache: GlassCache, nextTrackPosition: Boolean) {
        cache = nextCache
        trackPosition = nextTrackPosition
        if (backdrop !== nextBackdrop) {
            backdrop = nextBackdrop
            if (isAttached) {
                syncSubscription()
            }
        }
    }

    private fun syncSubscription() {
        val prev = subscribedTo
        val next = backdrop
        if (prev === next) return
        prev?.detachObserver(this)
        next?.attachObserver(this)
        subscribedTo = next
        lastDrawnVersion = -1L
        lastDrawnShaderRev = -1L
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!trackPosition) return
        cache.lastCoords = coordinates
        val pos = coordinates.positionInRoot()
        val prev = cache.elementOffset
        if (abs(pos.x - prev.x) > 0.5f || abs(pos.y - prev.y) > 0.5f) {
            cache.elementOffset = pos
            if (isAttached) {
                invalidateDraw()
            }
        }
    }

    override fun onBackdropUpdated() {
        val currentVersion = backdrop?.version ?: -1L
        val currentShaderRev = backdrop?.staticShaderRevision ?: -1L
        if (isAttached && (currentVersion != lastDrawnVersion || currentShaderRev != lastDrawnShaderRev)) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        lastDrawnVersion = backdrop?.version ?: -1L
        lastDrawnShaderRev = backdrop?.staticShaderRevision ?: -1L
        drawContent()
    }
}

private class FerricBackdropTargetElement(
    private val backdrop: FerricBackdropState?,
    private val cache: GlassCache,
    private val trackPosition: Boolean,
) : ModifierNodeElement<FerricBackdropTargetNode>() {
    override fun create(): FerricBackdropTargetNode = FerricBackdropTargetNode(backdrop, cache, trackPosition)

    override fun update(node: FerricBackdropTargetNode) {
        node.update(backdrop, cache, trackPosition)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "ferricBackdropTarget"
    }

    override fun equals(other: Any?): Boolean =
        other is FerricBackdropTargetElement &&
            backdrop === other.backdrop &&
            cache === other.cache &&
            trackPosition == other.trackPosition

    override fun hashCode(): Int {
        var result = backdrop?.hashCode() ?: 0
        result = 31 * result + cache.hashCode()
        result = 31 * result + trackPosition.hashCode()
        return result
    }
}

/**
 * Captures the underlying scrollable surface at 1:1 screen resolution into [backdrop] so sibling
 * [HERO_LENS] overlays above it can render crisp single-pass optical Liquid Glass refraction.
 */
private val activeBackdropRecordDepth = ThreadLocal.withInitial { 0 }

fun Modifier.ferricBackdropSource(
    backdrop: FerricBackdropState,
    enabled: Boolean = true,
    freezeCapture: Boolean = false,
): Modifier =
    this
        .graphicsLayer()
        .onGloballyPositioned { coords ->
            if (enabled) {
                backdrop.sourceCoords = coords
                backdrop.rootOffset = coords.positionInRoot()
            }
        }
        .drawWithContent {
            if (enabled) {
                // Subscribe Layer 1 recording to explicit tab/scroll/detail invalidations so
                // child RenderNode alpha crossfades never leave Layer 2 refraction frozen on the prior tab.
                val unusedTick = backdrop.refreshTick
                if (unusedTick == Int.MIN_VALUE) {
                    drawContent()
                    return@drawWithContent
                }
            }
            val recordDepth = activeBackdropRecordDepth.get() ?: 0
            val preBlurReady = backdrop.preBlurredLayer == null || backdrop.isPreBlurred
            if (enabled && freezeCapture && backdrop.hasRecorded && preBlurReady) {
                // During rapid 220ms full-screen crossfades, keep painting live UI directly without
                // re-recording both fading layers into a full-screen FBO + 2x RenderEffect passes.
                drawContent()
            } else if (enabled && recordDepth == 0 && !backdrop.isRecordingSource && size.width >= 1f && size.height >= 1f) {
                backdrop.isRecordingSource = true
                activeBackdropRecordDepth.set(recordDepth + 1)
                try {
                    backdrop.graphicsLayer.record {
                        this@drawWithContent.drawContent()
                    }
                    backdrop.contentSize = IntSize(
                        size.width.roundToInt().coerceAtLeast(1),
                        size.height.roundToInt().coerceAtLeast(1),
                    )
                    val preLayer = backdrop.preBlurredLayer
                    if (preLayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        // Preserve exact 1:1 native-resolution hardware Gaussian optical softening
                        // + natural 1.16x glass vibrancy (zero quality loss on Liquid Glass edges).
                        val blurPx = 1.8.dp.toPx().coerceIn(1.5f, 10f)
                        if (backdrop.preBlurEffect == null || abs(backdrop.preBlurRadiusPx - blurPx) > 0.35f) {
                            backdrop.preBlurRadiusPx = blurPx
                            backdrop.preBlurEffect = GlassApi31Bridge.buildPreBlurEffect(
                                blurPx = blurPx,
                                saturation = 1.16f,
                            )
                        }
                        preLayer.clip = true
                        preLayer.renderEffect = backdrop.preBlurEffect
                        preLayer.record(size = backdrop.contentSize) {
                            drawLayer(backdrop.graphicsLayer)
                        }
                        backdrop.isPreBlurred = true
                    } else {
                        backdrop.isPreBlurred = false
                    }
                    backdrop.version++
                    val firstRecord = !backdrop.recordedFlag
                    if (firstRecord) {
                        backdrop.recordedFlag = true
                        backdrop.hasRecorded = true
                    }
                    backdrop.firstRecordPending = firstRecord
                } finally {
                    activeBackdropRecordDepth.set(recordDepth)
                    backdrop.isRecordingSource = false
                }
                drawLayer(backdrop.graphicsLayer)
                backdrop.notifyObservers(scheduleDeferred = backdrop.firstRecordPending)
                backdrop.firstRecordPending = false
            } else {
                drawContent()
            }
        }

// Unified Optical Liquid Glass AGSL shader (API 33+):
// Models the Android Home Pill / iOS 26 / MaterialGlass 3D curved meniscus + Snell's Law
// refraction + chromatic edge dispersion + mirrored 45-degree Fresnel rim across EVERY surface
// (compact pills, popups, bottom sheets, dialogs, and Share Cards).
// Uses a C3-continuous meniscus profile (m = q^2 * (2 - q)) so the outer lip keeps full thick
// curved lens magnification while h', h'', h''' all reach 0 at d == bevelWidth -> ZERO inner
// rectangular Mach-band border seam even on large cards and Share Cards.
private const val REFRACTION_DISPERSION_AGSL = """
uniform shader content;
uniform float2 bufferSize;
uniform float4 backdropBounds;
uniform float2 halfSize;
uniform float minHalf;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float bevelWidth;
uniform float extrusion;
uniform float refractionStrength;
uniform float chromaticAberration;
uniform float rimStrength;
uniform float rimFloor;
uniform float brightGuard;

// Positive inside, 0 at edge, negative outside (supports per-corner radii: TL, TR, BR, BL).
float sdRoundedRectInside(float2 p, float2 hs, float4 radii, out float2 gradIn) {
    float2 side = p.x > 0.0 ? radii.yz : radii.xw;
    float r = p.y > 0.0 ? side.y : side.x;
    r = clamp(r, 0.0, min(hs.x, hs.y));
    float2 q = abs(p) - hs + r;
    float2 s = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    if (q.x > 0.0 && q.y > 0.0) {
        float lq = max(length(q), 1e-4);
        gradIn = -s * (q / lq);
        return r - lq;
    } else if (q.x > q.y) {
        gradIn = float2(-s.x, 0.0);
        return r - q.x;
    } else {
        gradIn = float2(0.0, -s.y);
        return r - q.y;
    }
}

// Analytical 1-tap C3-continuous meniscus normal (4x fewer SDF + sqrt ops than finite differences).
float3 meniscusNormal(float d, float2 gradIn, float bw, float extr) {
    float safeBw = max(bw, 1.0);
    float t = clamp(d / safeBw, 0.0, 1.0);
    float u = 1.0 - t;
    float m = u * u * (2.0 - u);
    float dhdd = (extr / safeBw) * m * u * (4.0 - 3.0 * u) / sqrt(max(1.0 - m * m, 0.028));
    return normalize(float3(-dhdd * gradIn.x, -dhdd * gradIn.y, 1.0));
}

half3 applyBrightGuard(half3 rgb) {
    if (brightGuard <= 0.005) return rgb;
    float luma = dot(rgb, half3(0.299, 0.587, 0.114));
    float g = smoothstep(0.40, 0.80, luma) * brightGuard;
    return mix(rgb, half3(0.04, 0.05, 0.08), half(g));
}

half4 main(float2 coord) {
    float2 pillCoord = coord + offset;
    float2 centered = pillCoord - halfSize;
    float2 gradIn;
    float d = sdRoundedRectInside(centered, halfSize, cornerRadii, gradIn);
    float2 safeMin = max(float2(0.5), backdropBounds.xy);
    float2 safeMax = min(max(bufferSize - float2(0.5), float2(1.0)), max(backdropBounds.zw, safeMin + float2(1.0)));

    // Smooth C-infinity isotropic convex lens magnification across the ENTIRE glass body so the
    // center feels like genuine curved liquid crystal on both pills and large bottom sheets.
    float refRad = max(min(halfSize.x, halfSize.y), 16.0);
    float2 uDom = centered / (refRad * 1.40);
    float2 domeOffset = -(uDom / (1.0 + 0.42 * dot(uDom, uDom))) * min(refRad * 0.24, 34.0);

    if (d >= bevelWidth) {
        half4 domeS = content.eval(clamp(coord + domeOffset, safeMin, safeMax));
        return half4(applyBrightGuard(domeS.rgb), domeS.a);
    }

    float3 n = meniscusNormal(d, gradIn, bevelWidth, extrusion);
    float3 viewDir = float3(0.0, 0.0, 1.0);
    float eta = 1.0 / 1.5;
    float3 refracted = refract(viewDir, n, eta);

    float2 refOffset = domeOffset + refracted.xy * refractionStrength;
    float2 abOffset = refracted.xy * chromaticAberration;

    half4 refrG = content.eval(clamp(coord + refOffset, safeMin, safeMax));
    half3 rgb;
    if (chromaticAberration > 0.05) {
        half r = content.eval(clamp(coord + refOffset + abOffset, safeMin, safeMax)).r;
        half b = content.eval(clamp(coord + refOffset - abOffset, safeMin, safeMax)).b;
        rgb = half3(r, refrG.g, b);
    } else {
        rgb = refrG.rgb;
    }
    rgb = applyBrightGuard(rgb);

    float fresnel = clamp(1.0 - n.z, 0.0, 1.0);
    float2 lightDir = float2(0.70710677, 0.70710677);
    float2 rimDir = normalize(n.xy + float2(1e-5, 0.0));
    float directional = pow(abs(dot(rimDir, lightDir)), 4.0);
    float rim = fresnel * (rimFloor + (1.0 - rimFloor) * directional) * rimStrength;

    half3 lit = clamp(rgb + half3(rim), half3(0.0), half3(1.0));
    return half4(lit, refrG.a);
}
"""

// Zero-FBO Direct Optical Liquid Glass AGSL shader (API 33+):
// Analytical 1-tap C3-continuous meniscus Snell's Law refraction + RGB chromatic dispersion +
// adaptive bright-area contrast guard + 45-degree Fresnel specular rim, sampling the shared 1:1
// native hardware-blurred static backdrop BitmapShader directly on the main Canvas -> 0 FBOs!
private const val DIRECT_REFRACTION_AGSL = """
uniform shader content;
uniform float2 backdropSize;
uniform float2 cardOrigin;
uniform float2 halfSize;
uniform float4 cornerRadii;
uniform float bevelWidth;
uniform float extrusion;
uniform float refractionStrength;
uniform float chromaticAberration;
uniform float rimStrength;
uniform float rimFloor;
uniform float brightGuard;

float sdRoundedRectInside(float2 p, float2 hs, float4 radii, out float2 gradIn) {
    float2 side = p.x > 0.0 ? radii.yz : radii.xw;
    float r = p.y > 0.0 ? side.y : side.x;
    r = clamp(r, 0.0, min(hs.x, hs.y));
    float2 q = abs(p) - hs + r;
    float2 s = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    if (q.x > 0.0 && q.y > 0.0) {
        float lq = max(length(q), 1e-4);
        gradIn = -s * (q / lq);
        return r - lq;
    } else if (q.x > q.y) {
        gradIn = float2(-s.x, 0.0);
        return r - q.x;
    } else {
        gradIn = float2(0.0, -s.y);
        return r - q.y;
    }
}

float3 meniscusNormal(float d, float2 gradIn, float bw, float extr) {
    float safeBw = max(bw, 1.0);
    float t = clamp(d / safeBw, 0.0, 1.0);
    float u = 1.0 - t;
    float m = u * u * (2.0 - u);
    float dhdd = (extr / safeBw) * m * u * (4.0 - 3.0 * u) / sqrt(max(1.0 - m * m, 0.028));
    return normalize(float3(-dhdd * gradIn.x, -dhdd * gradIn.y, 1.0));
}

half3 applyBrightGuard(half3 rgb) {
    if (brightGuard <= 0.005) return rgb;
    float luma = dot(rgb, half3(0.299, 0.587, 0.114));
    float g = smoothstep(0.40, 0.80, luma) * brightGuard;
    return mix(rgb, half3(0.04, 0.05, 0.08), half(g));
}

half4 main(float2 coord) {
    float2 centered = coord - halfSize;
    float2 gradIn;
    float d = sdRoundedRectInside(centered, halfSize, cornerRadii, gradIn);
    float2 safeMin = float2(1.0);
    float2 safeMax = max(backdropSize - float2(1.0), float2(2.0));
    float2 screenCoord = cardOrigin + coord;

    // Smooth C-infinity isotropic convex lens magnification across the ENTIRE glass body so the
    // center feels like genuine curved liquid crystal on both pills and large bottom sheets.
    float refRad = max(min(halfSize.x, halfSize.y), 16.0);
    float2 uDom = centered / (refRad * 1.40);
    float2 domeOffset = -(uDom / (1.0 + 0.42 * dot(uDom, uDom))) * min(refRad * 0.24, 34.0);

    if (d >= bevelWidth) {
        half4 domeS = content.eval(clamp(screenCoord + domeOffset, safeMin, safeMax));
        return half4(applyBrightGuard(domeS.rgb), domeS.a);
    }

    float3 n = meniscusNormal(d, gradIn, bevelWidth, extrusion);
    float3 viewDir = float3(0.0, 0.0, 1.0);
    float eta = 1.0 / 1.5;
    float3 refracted = refract(viewDir, n, eta);

    float2 refOffset = domeOffset + refracted.xy * refractionStrength;
    float2 abOffset = refracted.xy * chromaticAberration;

    half4 refrG = content.eval(clamp(screenCoord + refOffset, safeMin, safeMax));
    half3 rgb;
    if (chromaticAberration > 0.05) {
        half r = content.eval(clamp(screenCoord + refOffset + abOffset, safeMin, safeMax)).r;
        half b = content.eval(clamp(screenCoord + refOffset - abOffset, safeMin, safeMax)).b;
        rgb = half3(r, refrG.g, b);
    } else {
        rgb = refrG.rgb;
    }
    rgb = applyBrightGuard(rgb);

    float fresnel = clamp(1.0 - n.z, 0.0, 1.0);
    float2 lightDir = float2(0.70710677, 0.70710677);
    float2 rimDir = normalize(n.xy + float2(1e-5, 0.0));
    float directional = pow(abs(dot(rimDir, lightDir)), 4.0);
    float rim = fresnel * (rimFloor + (1.0 - rimFloor) * directional) * rimStrength;

    half3 lit = clamp(rgb + half3(rim), half3(0.0), half3(1.0));
    return half4(lit, refrG.a);
}
"""

// Directional 45-degree specular rim catchlight + ambient bounce AGSL shader.
private const val SPECULAR_RIM_AGSL = """
uniform float2 halfSize;
uniform float minHalf;
uniform float cornerRadius;
uniform float2 lightDir;
uniform float falloff;
uniform float4 topColor;
uniform float4 bottomColor;

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float2 s = float2(coord.x >= 0.0 ? 1.0 : -1.0, coord.y >= 0.0 ? 1.0 : -1.0);
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return s * normalize(max(cornerCoord, 0.0) + float2(1e-5));
    } else {
        float band = max(min(halfSize.x, halfSize.y) * 0.45, 16.0);
        float w = smoothstep(-band, band, cornerCoord.x - cornerCoord.y);
        return s * normalize(float2(w, 1.0 - w) + float2(1e-5));
    }
}

half4 main(float2 coord) {
    float2 centered = coord - halfSize;
    float r = min(cornerRadius, minHalf);
    float2 g = gradSdRoundedRect(centered, halfSize, r);
    float d = dot(g, lightDir);
    float intensity = pow(max(abs(d), 1e-4), falloff);
    float4 rim = d >= 0.0 ? topColor : bottomColor;
    float a = clamp(rim.a * (0.10 + intensity * 0.90), 0.0, 1.0);
    return half4(rim.rgb * a, a);
}
"""

private class GlassCache {
    var elementOffset: Offset = Offset.Zero
    var lastCoords: LayoutCoordinates? = null
    var lastUsedPoly: Boolean = false
    val lastQuad: FloatArray = FloatArray(8) { Float.NaN }
    val invMatrix: android.graphics.Matrix = android.graphics.Matrix()
    val srcQuadBuf: FloatArray = FloatArray(8)
    val dstQuadBuf: FloatArray = FloatArray(8)
    val bgCornerBuf: FloatArray = FloatArray(8)
    var lastSize: IntSize = IntSize.Zero
    var lastPadPx: Int = -1
    var lastRadiusPx: Float = -1f
    var lastTlRadiusPx: Float = -1f
    var lastTrRadiusPx: Float = -1f
    var lastBrRadiusPx: Float = -1f
    var lastBlRadiusPx: Float = -1f
    var lastBlurPx: Float = -1f
    var lastSaturation: Float = -1f
    var lastRefractionHeightPx: Float = -1f
    var lastRefractionAmountPx: Float = -1f
    var lastLightMode: Boolean = false
    var lastDispersion: Float = -1f
    var lastSharpDiagonals: Boolean = false
    var lastIosOptics: Boolean = false
    var lastSkipPreBlur: Boolean = false
    var lastRecordedVersion: Long = -1L
    var lastDx: Float = Float.NaN
    var lastDy: Float = Float.NaN
    var lastBMinX: Float = Float.NaN
    var lastBMinY: Float = Float.NaN
    var lastBMaxX: Float = Float.NaN
    var lastBMaxY: Float = Float.NaN
    var cachedEffect: androidx.compose.ui.graphics.RenderEffect? = null
    var cachedBaseBlur: Any? = null
    var lastBaseBlurPx: Float = -1f
    var lastBaseSat: Float = -1f
    var allocW: Int = 0
    var allocH: Int = 0
    var peakAllocW: Int = 0
    var peakAllocH: Int = 0
    var shrinkStableFrames: Int = 0
    var lastAllocW: Int = -1
    var lastAllocH: Int = -1
    var refractionShader: Any? = null
    var directShader: Any? = null
    var lastDirectBgShader: BitmapShader? = null
    var lastDirectBgSize: IntSize = IntSize.Zero
    var lastDirectCardSize: IntSize = IntSize.Zero
    var lastDirectTl: Float = -1f
    var lastDirectTr: Float = -1f
    var lastDirectBr: Float = -1f
    var lastDirectBl: Float = -1f
    var lastDirectRefHeight: Float = -1f
    var lastDirectRefAmount: Float = -1f
    var lastDirectDispersion: Float = -1f
    var lastDirectBrightGuard: Float = -1f
    val directPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    var rimShader: Any? = null
    var cachedRimBrush: ShaderBrush? = null
    var lastRimSize: IntSize = IntSize.Zero
    var lastRimRadiusPx: Float = -1f
    var lastRimLightMode: Boolean = false
    var cachedPath: Path = Path()
    var cachedRimPath: Path = Path()
    var cachedPathSize: Size = Size.Zero
    var cachedPathTl: Float = -1f
    var cachedPathTr: Float = -1f
    var cachedPathBr: Float = -1f
    var cachedPathBl: Float = -1f
    var cachedRimInset: Float = -1f
}

@RequiresApi(Build.VERSION_CODES.S)
private object GlassApi31Bridge {
    @androidx.annotation.DoNotInline
    fun buildPreBlurEffect(
        blurPx: Float,
        saturation: Float,
    ): androidx.compose.ui.graphics.RenderEffect {
        val satMatrix = ColorMatrix().apply {
            setSaturation(saturation.coerceIn(1.0f, 2.2f))
        }
        val satEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(satMatrix))
        val clampedBlur = blurPx.coerceIn(1f, 64f)
        return RenderEffect.createBlurEffect(
            clampedBlur,
            clampedBlur,
            satEffect,
            Shader.TileMode.CLAMP,
        ).asComposeRenderEffect()
    }

    @androidx.annotation.DoNotInline
    fun buildEffect(
        cache: GlassCache,
        paddedWidthPx: Float,
        paddedHeightPx: Float,
        backdropMinX: Float,
        backdropMinY: Float,
        backdropMaxX: Float,
        backdropMaxY: Float,
        widthPx: Float,
        heightPx: Float,
        padPx: Float,
        tlRadiusPx: Float,
        trRadiusPx: Float,
        brRadiusPx: Float,
        blRadiusPx: Float,
        blurPx: Float,
        saturation: Float,
        refractionHeightPx: Float,
        refractionAmountPx: Float,
        dispersion: Float,
        sharpDiagonals: Boolean,
        iosOptics: Boolean = false,
        skipPreBlur: Boolean = false,
        brightGuard: Float = 0.0f,
    ): androidx.compose.ui.graphics.RenderEffect {
        if (skipPreBlur &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            refractionAmountPx > 0.5f &&
            refractionHeightPx > 0.5f
        ) {
            return GlassApi33Bridge.chainRefraction(
                cache = cache,
                baseBlur = null,
                paddedWidthPx = paddedWidthPx,
                paddedHeightPx = paddedHeightPx,
                backdropMinX = backdropMinX,
                backdropMinY = backdropMinY,
                backdropMaxX = backdropMaxX,
                backdropMaxY = backdropMaxY,
                widthPx = widthPx,
                heightPx = heightPx,
                padPx = padPx,
                tlRadiusPx = tlRadiusPx,
                trRadiusPx = trRadiusPx,
                brRadiusPx = brRadiusPx,
                blRadiusPx = blRadiusPx,
                refractionHeightPx = refractionHeightPx,
                refractionAmountPx = refractionAmountPx,
                dispersion = dispersion,
                sharpDiagonals = sharpDiagonals,
                iosOptics = iosOptics,
                brightGuard = brightGuard,
            )
        }
        val clampedSat = saturation.coerceIn(1.0f, 2.2f)
        val clampedBlur = blurPx.coerceIn(1f, 64f)
        val blurEffect = (cache.cachedBaseBlur as? RenderEffect)?.takeIf {
            abs(cache.lastBaseBlurPx - clampedBlur) <= 0.15f &&
                abs(cache.lastBaseSat - clampedSat) <= 0.01f
        } ?: run {
            val satMatrix = ColorMatrix().apply {
                setSaturation(clampedSat)
            }
            val satEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(satMatrix))
            RenderEffect.createBlurEffect(
                clampedBlur,
                clampedBlur,
                satEffect,
                Shader.TileMode.CLAMP,
            ).also {
                cache.cachedBaseBlur = it
                cache.lastBaseBlurPx = clampedBlur
                cache.lastBaseSat = clampedSat
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            refractionAmountPx <= 0.5f ||
            refractionHeightPx <= 0.5f
        ) {
            return blurEffect.asComposeRenderEffect()
        }
        return GlassApi33Bridge.chainRefraction(
            cache = cache,
            baseBlur = blurEffect,
            paddedWidthPx = paddedWidthPx,
            paddedHeightPx = paddedHeightPx,
            backdropMinX = backdropMinX,
            backdropMinY = backdropMinY,
            backdropMaxX = backdropMaxX,
            backdropMaxY = backdropMaxY,
            widthPx = widthPx,
            heightPx = heightPx,
            padPx = padPx,
            tlRadiusPx = tlRadiusPx,
            trRadiusPx = trRadiusPx,
            brRadiusPx = brRadiusPx,
            blRadiusPx = blRadiusPx,
            refractionHeightPx = refractionHeightPx,
            refractionAmountPx = refractionAmountPx,
            dispersion = dispersion,
            sharpDiagonals = sharpDiagonals,
            iosOptics = iosOptics,
            brightGuard = brightGuard,
        )
    }

    @androidx.annotation.DoNotInline
    fun isCrossWindowBlurEnabled(context: android.content.Context): Boolean = runCatching {
        context.getSystemService(android.view.WindowManager::class.java)?.isCrossWindowBlurEnabled == true
    }.getOrDefault(false)

    @androidx.annotation.DoNotInline
    fun applyWindowBlur(window: android.view.Window, radiusPx: Int, dimAmount: Float? = null) {
        runCatching {
            if (radiusPx > 0) {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.apply {
                    blurBehindRadius = radiusPx
                }
            }
            window.setBackgroundBlurRadius(radiusPx)
            if (dimAmount != null) {
                window.setDimAmount(dimAmount.coerceIn(0f, 0.8f))
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object GlassApi33Bridge {
    @androidx.annotation.DoNotInline
    fun chainRefraction(
        cache: GlassCache,
        baseBlur: RenderEffect?,
        paddedWidthPx: Float,
        paddedHeightPx: Float,
        backdropMinX: Float,
        backdropMinY: Float,
        backdropMaxX: Float,
        backdropMaxY: Float,
        widthPx: Float,
        heightPx: Float,
        padPx: Float,
        tlRadiusPx: Float,
        trRadiusPx: Float,
        brRadiusPx: Float,
        blRadiusPx: Float,
        refractionHeightPx: Float,
        refractionAmountPx: Float,
        dispersion: Float,
        sharpDiagonals: Boolean,
        iosOptics: Boolean = false,
        brightGuard: Float = 0.0f,
    ): androidx.compose.ui.graphics.RenderEffect = runCatching {
        val shader = (cache.refractionShader as? RuntimeShader)
            ?: RuntimeShader(REFRACTION_DISPERSION_AGSL).also { cache.refractionShader = it }
        val halfW = (widthPx * 0.5f).coerceAtLeast(1f)
        val halfH = (heightPx * 0.5f).coerceAtLeast(1f)
        val minHalf = min(halfW, halfH)
        shader.setFloatUniform("bufferSize", paddedWidthPx, paddedHeightPx)
        shader.setFloatUniform("backdropBounds", backdropMinX, backdropMinY, backdropMaxX, backdropMaxY)
        shader.setFloatUniform("halfSize", halfW, halfH)
        shader.setFloatUniform("minHalf", minHalf)
        shader.setFloatUniform("offset", -padPx, -padPx)
        shader.setFloatUniform(
            "cornerRadii",
            tlRadiusPx.coerceAtMost(minHalf),
            trRadiusPx.coerceAtMost(minHalf),
            brRadiusPx.coerceAtMost(minHalf),
            blRadiusPx.coerceAtMost(minHalf),
        )
        // Crystal-clear achromatic iOS 26 / MaterialGlass convex optical bevel across ALL sizes:
        // preserve true ~0.42 meniscus slope even on large bottom sheets (avoiding the old 16px
        // extrusion cap that flattened large sheet refraction >4x compared to pills).
        val minDim = min(widthPx, heightPx)
        val bevelPx = refractionHeightPx.coerceIn(minDim * 0.06f, minHalf * 0.48f)
        val extrusionPx = (bevelPx * 0.42f).coerceIn(5.0f, 44.0f)
        val refStrengthPx = (refractionAmountPx * 1.10f).coerceIn(28f, 96f)
        val aberrationPx = 0f
        shader.setFloatUniform("bevelWidth", bevelPx)
        shader.setFloatUniform("extrusion", extrusionPx)
        shader.setFloatUniform("refractionStrength", refStrengthPx)
        shader.setFloatUniform("chromaticAberration", aberrationPx)
        shader.setFloatUniform("rimStrength", 0.80f)
        shader.setFloatUniform("rimFloor", 0.16f)
        shader.setFloatUniform("brightGuard", brightGuard)
        val lensEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
        if (baseBlur != null) {
            RenderEffect.createChainEffect(lensEffect, baseBlur).asComposeRenderEffect()
        } else {
            lensEffect.asComposeRenderEffect()
        }
    }.getOrElse {
        (baseBlur ?: RenderEffect.createBlurEffect(6f, 6f, Shader.TileMode.CLAMP)).asComposeRenderEffect()
    }

    @androidx.annotation.DoNotInline
    fun buildRimBrush(
        cache: GlassCache,
        widthPx: Float,
        heightPx: Float,
        radiusPx: Float,
        isLight: Boolean,
        iosOptics: Boolean = false,
    ): ShaderBrush? = runCatching {
        val shader = (cache.rimShader as? RuntimeShader)
            ?: RuntimeShader(SPECULAR_RIM_AGSL).also { cache.rimShader = it }
        val halfW = (widthPx * 0.5f).coerceAtLeast(1f)
        val halfH = (heightPx * 0.5f).coerceAtLeast(1f)
        val minHalf = min(halfW, halfH)
        val useFullDome = iosOptics || min(widthPx, heightPx) >= 290f
        shader.setFloatUniform("halfSize", halfW, halfH)
        shader.setFloatUniform("minHalf", minHalf)
        shader.setFloatUniform("cornerRadius", radiusPx.coerceAtMost(minHalf))
        shader.setFloatUniform("lightDir", -0.70710677f, -0.70710677f)
        shader.setFloatUniform("falloff", if (useFullDome) 1.95f else 1.35f)
        if (useFullDome) {
            // Crisp jewel-cut specular rim for large cards, sheets & Share Cards
            shader.setFloatUniform("topColor", 1.0f, 1.0f, 1.0f, if (isLight) 0.64f else 0.62f)
            shader.setFloatUniform("bottomColor", 0.92f, 0.96f, 1.0f, if (isLight) 0.22f else 0.28f)
        } else if (isLight) {
            shader.setFloatUniform("topColor", 1.0f, 1.0f, 1.0f, 0.82f)
            shader.setFloatUniform("bottomColor", 0.06f, 0.07f, 0.09f, 0.18f)
        } else {
            shader.setFloatUniform("topColor", 1.0f, 1.0f, 1.0f, 0.74f)
            shader.setFloatUniform("bottomColor", 0.90f, 0.96f, 1.0f, 0.32f)
        }
        ShaderBrush(shader).also { cache.cachedRimBrush = it }
    }.getOrNull()

    @androidx.annotation.DoNotInline
    fun prepareDirectShader(
        cache: GlassCache,
        bgShader: BitmapShader,
        bgSize: IntSize,
        dx: Float,
        dy: Float,
        widthPx: Float,
        heightPx: Float,
        tlRadiusPx: Float,
        trRadiusPx: Float,
        brRadiusPx: Float,
        blRadiusPx: Float,
        refractionHeightPx: Float,
        refractionAmountPx: Float,
        dispersion: Float,
        brightGuard: Float,
    ): Boolean = runCatching {
        val shader = (cache.directShader as? RuntimeShader)
            ?: RuntimeShader(DIRECT_REFRACTION_AGSL).also { cache.directShader = it }
        if (cache.lastDirectBgShader !== bgShader) {
            shader.setInputShader("content", bgShader)
            cache.lastDirectBgShader = bgShader
        }
        val cardSize = IntSize(widthPx.roundToInt().coerceAtLeast(1), heightPx.roundToInt().coerceAtLeast(1))
        val geomDirty = cache.lastDirectCardSize != cardSize ||
            cache.lastDirectBgSize != bgSize ||
            abs(cache.lastDirectTl - tlRadiusPx) > 0.25f ||
            abs(cache.lastDirectTr - trRadiusPx) > 0.25f ||
            abs(cache.lastDirectBr - brRadiusPx) > 0.25f ||
            abs(cache.lastDirectBl - blRadiusPx) > 0.25f ||
            abs(cache.lastDirectRefHeight - refractionHeightPx) > 0.25f ||
            abs(cache.lastDirectRefAmount - refractionAmountPx) > 0.25f ||
            abs(cache.lastDirectDispersion - dispersion) > 0.02f ||
            abs(cache.lastDirectBrightGuard - brightGuard) > 0.01f
        if (geomDirty) {
            cache.lastDirectCardSize = cardSize
            cache.lastDirectBgSize = bgSize
            cache.lastDirectTl = tlRadiusPx
            cache.lastDirectTr = trRadiusPx
            cache.lastDirectBr = brRadiusPx
            cache.lastDirectBl = blRadiusPx
            cache.lastDirectRefHeight = refractionHeightPx
            cache.lastDirectRefAmount = refractionAmountPx
            cache.lastDirectDispersion = dispersion
            cache.lastDirectBrightGuard = brightGuard
            val halfW = (widthPx * 0.5f).coerceAtLeast(1f)
            val halfH = (heightPx * 0.5f).coerceAtLeast(1f)
            val minHalf = min(halfW, halfH)
            val minDim = min(widthPx, heightPx)
            val bevelPx = refractionHeightPx.coerceIn(minDim * 0.06f, minHalf * 0.48f)
            val extrusionPx = (bevelPx * 0.42f).coerceIn(5.0f, 44.0f)
            val refStrengthPx = (refractionAmountPx * 1.10f).coerceIn(28f, 96f)
            val aberrationPx = 0f
            shader.setFloatUniform("backdropSize", bgSize.width.toFloat(), bgSize.height.toFloat())
            shader.setFloatUniform("halfSize", halfW, halfH)
            shader.setFloatUniform(
                "cornerRadii",
                tlRadiusPx.coerceAtMost(minHalf),
                trRadiusPx.coerceAtMost(minHalf),
                brRadiusPx.coerceAtMost(minHalf),
                blRadiusPx.coerceAtMost(minHalf),
            )
            shader.setFloatUniform("bevelWidth", bevelPx)
            shader.setFloatUniform("extrusion", extrusionPx)
            shader.setFloatUniform("refractionStrength", refStrengthPx)
            shader.setFloatUniform("chromaticAberration", aberrationPx)
            shader.setFloatUniform("rimStrength", 0.70f)
            shader.setFloatUniform("rimFloor", 0.15f)
            shader.setFloatUniform("brightGuard", brightGuard)
        }
        shader.setFloatUniform("cardOrigin", dx, dy)
        cache.directPaint.shader = shader
        true
    }.getOrDefault(false)

    @androidx.annotation.DoNotInline
    fun prewarm() {
        runCatching {
            RuntimeShader(DIRECT_REFRACTION_AGSL).apply {
                setFloatUniform("backdropSize", 1080f, 2400f)
                setFloatUniform("cardOrigin", 0f, 0f)
                setFloatUniform("halfSize", 100f, 40f)
                setFloatUniform("cornerRadii", 24f, 24f, 24f, 24f)
                setFloatUniform("bevelWidth", 18f)
                setFloatUniform("extrusion", 6f)
                setFloatUniform("refractionStrength", 48f)
                setFloatUniform("chromaticAberration", 0f)
                setFloatUniform("rimStrength", 0.70f)
                setFloatUniform("rimFloor", 0.15f)
                setFloatUniform("brightGuard", 0.36f)
            }
            RuntimeShader(REFRACTION_DISPERSION_AGSL).apply {
                setFloatUniform("bufferSize", 256f, 128f)
                setFloatUniform("backdropBounds", 1f, 1f, 255f, 127f)
                setFloatUniform("halfSize", 100f, 40f)
                setFloatUniform("minHalf", 40f)
                setFloatUniform("offset", -24f, -24f)
                setFloatUniform("cornerRadii", 40f, 40f, 40f, 40f)
                setFloatUniform("bevelWidth", 18f)
                setFloatUniform("extrusion", 8f)
                setFloatUniform("refractionStrength", 48f)
                setFloatUniform("chromaticAberration", 0f)
                setFloatUniform("rimStrength", 0.70f)
                setFloatUniform("rimFloor", 0.15f)
                setFloatUniform("brightGuard", 0.42f)
            }
            RuntimeShader(SPECULAR_RIM_AGSL).apply {
                setFloatUniform("halfSize", 100f, 40f)
                setFloatUniform("minHalf", 40f)
                setFloatUniform("cornerRadius", 40f)
                setFloatUniform("lightDir", -0.70710677f, -0.70710677f)
                setFloatUniform("falloff", 1f)
                setFloatUniform("topColor", 1f, 1f, 1f, 0.62f)
                setFloatUniform("bottomColor", 0.9f, 0.94f, 1f, 0.34f)
            }
        }
    }
}

/**
 * Optical Liquid Glass modifier for convex crystal lens refraction.
 *
 * When [tier] is [GlassTier.HERO_LENS] with a live [LocalBackdropState], executes ONE padded,
 * full-resolution chained `RenderEffect` (`ColorFilter(saturation) -> Blur -> AGSL Lens`) directly
 * from the parent 1:1 backdrop capture, eliminating multi-layer FBO flicker and edge bleed.
 * When [tier] is [GlassTier.FROSTED_PANEL] (or no live backdrop exists), renders translucent
 * frosted crystal glass with directional sheen and 45-degree specular rim.
 */
fun Modifier.ferricLiquidGlass(
    cornerRadius: Dp = 28.dp,
    blurRadius: Dp = 3.dp,
    refractionHeight: Dp = 22.dp,
    refractionAmount: Dp = 28.dp,
    chromaticDispersion: Float = 0.95f,
    tintAlpha: Float? = null,
    alwaysGlass: Boolean = false,
    tier: GlassTier = GlassTier.HERO_LENS,
    accentGlow: Color = Color.Unspecified,
    anchorAlphaOverride: Float? = null,
    screenOffsetProvider: (() -> Offset)? = null,
    saturation: Float = 1.55f,
    veilScale: Float = 0.76f,
    sharpDiagonals: Boolean = false,
    shapeOverride: RoundedCornerShape? = null,
    compensateParentTransform: Boolean = false,
    transformKey: Any? = null,
    iosGlassOptics: Boolean = false,
): Modifier = composed {
    val palette = LocalFerricPalette.current
    val backdrop = LocalBackdropState.current
    val useGlass = alwaysGlass || palette.isLiquidGlass

    if (!useGlass) {
        val shape = shapeOverride ?: RoundedCornerShape(cornerRadius)
        return@composed this
            .clip(shape)
            .background(palette.surface)
            .border(width = 1.dp, color = palette.border, shape = shape)
    }

    // Promote every Liquid Glass card & pill to real AGSL optical lens refraction whenever a live
    // backdrop exists. Static page backdrops use the Zero-FBO Direct RuntimeShader + BitmapShader
    // engine (0 GraphicsLayers, 0 FBOs, 0 RenderEffects during 120 FPS scroll!).
    val isHero = tier == GlassTier.HERO_LENS ||
        (backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    val effRefHeight = if (refractionHeight > 0.dp) refractionHeight else 20.dp
    val effRefAmount = if (refractionAmount > 0.dp) refractionAmount else 22.dp
    val effDispersion = if (chromaticDispersion > 0.01f) chromaticDispersion else 0.85f
    val useDirectStatic = isHero &&
        backdrop != null &&
        backdrop.usesStaticShader &&
        !iosGlassOptics &&
        !compensateParentTransform &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val glassLayer = if (isHero && backdrop != null && !useDirectStatic) rememberGraphicsLayer() else null
    val cache = remember { GlassCache() }
    val shape = shapeOverride ?: RoundedCornerShape(cornerRadius)
    val opacityNorm = palette.glassOpacity.coerceIn(0.20f, 0.95f)
    // Gentle linear range across 20%..95% frost slider so turning opacity up stays airy crystal
    // glass instead of turning into heavy near-opaque black.
    val opacityUserScale = (0.72f + (opacityNorm - 0.50f) * 0.45f).coerceIn(0.58f, 1.05f)

    // Luminous crystal veil: keep underlying background crisp & clear while guaranteeing
    // clean white text legibility over bright photo highlights.
    val baseVeilAlpha = if (palette.isLight) 0.54f else 0.58f
    val heroVeilAlpha = when {
        anchorAlphaOverride != null -> anchorAlphaOverride.coerceIn(0f, 0.85f)
        tintAlpha != null -> tintAlpha.coerceIn(0.05f, 0.85f)
        else -> (baseVeilAlpha * veilScale.coerceIn(0.25f, 1.15f) * opacityUserScale)
            .coerceIn(0.16f, if (palette.isLight) 0.66f else 0.56f)
    }
    val horizonDarkBase = lerp(Color(0xFF0A0D14), palette.glassTint, 0.18f)
    val heroVeilColor = if (palette.isLight) {
        Color.White.copy(alpha = heroVeilAlpha)
    } else {
        horizonDarkBase.copy(alpha = heroVeilAlpha)
    }

    val frostedVeilAlpha = when {
        palette.isLight -> (0.70f * opacityUserScale).coerceIn(0.52f, 0.88f)
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> (0.40f * opacityUserScale + 0.08f).coerceIn(0.36f, 0.56f)
        else -> (0.22f * opacityUserScale).coerceIn(0.14f, 0.32f)
    }
    val frostedBaseColor = if (palette.isLight) {
        Color.White.copy(alpha = frostedVeilAlpha)
    } else {
        lerp(Color(0xFF15171C), palette.glassTint, 0.24f).copy(alpha = frostedVeilAlpha)
    }
    val legacyHeroOpaqueAlpha = if (palette.isLight) {
        (0.88f + (opacityNorm - 0.15f) * 0.09f).coerceIn(0.88f, 0.96f)
    } else {
        (0.84f + (opacityNorm - 0.15f) * 0.14f).coerceIn(0.84f, 0.96f)
    }
    val legacyHeroAcrylicBase = if (palette.isLight) {
        lerp(Color(0xFFF6F1E6), palette.glassTint, 0.08f).copy(alpha = legacyHeroOpaqueAlpha)
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        // Luminous translucent crystal frost when an overlay pill/dialog has no direct backdrop FBO
        lerp(Color(0xFF202A3E), palette.glassTint, 0.32f).copy(
            alpha = (0.54f + (opacityNorm - 0.15f) * 0.12f).coerceIn(0.52f, 0.66f),
        )
    } else {
        lerp(Color(0xFF141926), palette.glassTint, 0.36f).copy(alpha = legacyHeroOpaqueAlpha)
    }
    val legacyBlurredSheetVeil = if (palette.isLight) {
        Color(0xFFFBF8F2).copy(alpha = (0.62f + opacityNorm * 0.22f).coerceIn(0.64f, 0.86f))
    } else {
        horizonDarkBase.copy(
            alpha = if (veilScale >= 0.45f) {
                (0.48f + opacityNorm * 0.24f).coerceIn(0.50f, 0.74f)
            } else {
                (0.24f + opacityNorm * 0.18f).coerceIn(0.26f, 0.46f)
            },
        )
    }

    val sheenBrush = remember(palette.isLight, isHero, accentGlow) {
        if (accentGlow != Color.Unspecified) {
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = if (palette.isLight) 0.28f else if (isHero) 0.11f else 0.08f),
                0.15f to lerp(Color.White, accentGlow, 0.50f).copy(alpha = if (isHero) 0.03f else 0.02f),
                0.80f to Color.Transparent,
                1.0f to Color.White.copy(alpha = if (palette.isLight) 0.10f else if (isHero) 0.05f else 0.03f),
            )
        } else {
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = if (palette.isLight) 0.24f else if (isHero) 0.10f else 0.07f),
                0.14f to Color.White.copy(alpha = if (palette.isLight) 0.04f else 0.015f),
                0.80f to Color.Transparent,
                1.0f to Color.White.copy(alpha = if (palette.isLight) 0.10f else if (isHero) 0.05f else 0.03f),
            )
        }
    }
    val rimStrokeBrush = remember(palette.isLight, accentGlow) {
        Brush.linearGradient(
            colors = if (palette.isLight) {
                listOf(
                    Color.White.copy(alpha = 0.90f),
                    Color.White.copy(alpha = 0.28f),
                    Color(0xFF1F222A).copy(alpha = 0.18f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.76f),
                    Color.White.copy(alpha = 0.14f),
                    (if (accentGlow != Color.Unspecified) accentGlow else Color(0xFFE6F0FF)).copy(alpha = 0.42f),
                )
            },
        )
    }

    this
        .then(
            if ((isHero && backdrop != null) || screenOffsetProvider == null) {
                FerricBackdropTargetElement(
                    backdrop = if (isHero) backdrop else null,
                    cache = cache,
                    trackPosition = screenOffsetProvider == null,
                )
            } else {
                Modifier
            },
        )
        .drawWithContent {
            val w = size.width
            val h = size.height
            if (w < 1f || h < 1f) {
                drawContent()
                return@drawWithContent
            }
            val intSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1))
            val maxR = min(w, h) * 0.5f
            val defaultR = min(cornerRadius.toPx(), maxR)
            val isRtl = layoutDirection == LayoutDirection.Rtl
            val topStartR = shapeOverride?.topStart?.toPx(size, this)?.coerceIn(0f, maxR) ?: defaultR
            val topEndR = shapeOverride?.topEnd?.toPx(size, this)?.coerceIn(0f, maxR) ?: defaultR
            val bottomEndR = shapeOverride?.bottomEnd?.toPx(size, this)?.coerceIn(0f, maxR) ?: defaultR
            val bottomStartR = shapeOverride?.bottomStart?.toPx(size, this)?.coerceIn(0f, maxR) ?: defaultR
            val tlR = if (isRtl) topEndR else topStartR
            val trR = if (isRtl) topStartR else topEndR
            val brR = if (isRtl) bottomStartR else bottomEndR
            val blR = if (isRtl) bottomEndR else bottomStartR
            val radiusPx = max(max(tlR, trR), max(brR, blR))
            val isLargeCard = iosGlassOptics || min(w, h) >= 290f
            val blurScale = if (iosGlassOptics) 1.0f else (0.76f + opacityNorm * 0.34f).coerceIn(0.68f, 1.15f)
            val baseBlurPx = blurRadius.toPx() * blurScale
            val blurPx = baseBlurPx.coerceIn(1.5f, 16f)
            val halfMinPx = min(w, h) * 0.5f
            val refHeightPx = effRefHeight.toPx().coerceAtMost(halfMinPx * 0.85f)
            val refAmountPx = effRefAmount.toPx().coerceAtMost(halfMinPx * 0.90f)
            val rimStrokePx = (if (isLargeCard) 0.90.dp else 1.0.dp).toPx()
            val inset = rimStrokePx * 0.5f

            if (cache.cachedPathSize != size ||
                cache.cachedPathTl != tlR ||
                cache.cachedPathTr != trR ||
                cache.cachedPathBr != brR ||
                cache.cachedPathBl != blR ||
                cache.cachedRimInset != inset
            ) {
                cache.cachedPath.reset()
                cache.cachedPath.addRoundRect(
                    RoundRect(
                        rect = Rect(Offset.Zero, size),
                        topLeft = CornerRadius(tlR, tlR),
                        topRight = CornerRadius(trR, trR),
                        bottomRight = CornerRadius(brR, brR),
                        bottomLeft = CornerRadius(blR, blR),
                    ),
                )
                cache.cachedRimPath.reset()
                cache.cachedRimPath.addRoundRect(
                    RoundRect(
                        rect = Rect(
                            Offset(inset, inset),
                            Size((w - rimStrokePx).coerceAtLeast(0f), (h - rimStrokePx).coerceAtLeast(0f)),
                        ),
                        topLeft = CornerRadius((tlR - inset).coerceAtLeast(0f), (tlR - inset).coerceAtLeast(0f)),
                        topRight = CornerRadius((trR - inset).coerceAtLeast(0f), (trR - inset).coerceAtLeast(0f)),
                        bottomRight = CornerRadius((brR - inset).coerceAtLeast(0f), (brR - inset).coerceAtLeast(0f)),
                        bottomLeft = CornerRadius((blR - inset).coerceAtLeast(0f), (blR - inset).coerceAtLeast(0f)),
                    ),
                )
                cache.cachedPathSize = size
                cache.cachedPathTl = tlR
                cache.cachedPathTr = trR
                cache.cachedPathBr = brR
                cache.cachedPathBl = blR
                cache.cachedRimInset = inset
            }

            // Scrollable in-page cards (useDirectStatic) use the hardware 45-degree diagonal
            // linear-gradient rimStrokeBrush to eliminate 20+ extra SPECULAR_RIM_AGSL RuntimeShader
            // passes per scroll frame, while floating Hero chrome keeps SPECULAR_RIM_AGSL.
            val useShaderRim = !useDirectStatic
            val rimGeometryDirty = useShaderRim && (
                cache.cachedRimBrush == null ||
                    cache.lastRimSize != intSize ||
                    cache.lastRimRadiusPx != radiusPx ||
                    cache.lastRimLightMode != palette.isLight
                )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && rimGeometryDirty) {
                GlassApi33Bridge.buildRimBrush(
                    cache = cache,
                    widthPx = w,
                    heightPx = h,
                    radiusPx = radiusPx,
                    isLight = palette.isLight,
                    iosOptics = iosGlassOptics,
                )
                cache.lastRimSize = intSize
                cache.lastRimRadiusPx = radiusPx
                cache.lastRimLightMode = palette.isLight
            }

            val activeBackdrop = backdrop
            val directBgShader = if (useDirectStatic) {
                activeBackdrop.staticBlurredShader
            } else {
                null
            }
            val canLiveRefract = !useDirectStatic &&
                isHero &&
                glassLayer != null &&
                activeBackdrop != null &&
                !activeBackdrop.isRecordingSource &&
                activeBackdrop.hasRecorded &&
                activeBackdrop.contentSize.width >= 4 &&
                activeBackdrop.contentSize.height >= 4 &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

            if (useDirectStatic &&
                directBgShader != null &&
                activeBackdrop.staticShaderSize.width >= 4 &&
                activeBackdrop.staticShaderSize.height >= 4
            ) {
                val elementPos = screenOffsetProvider?.invoke() ?: cache.elementOffset
                val dx = elementPos.x - activeBackdrop.rootOffset.x
                val dy = elementPos.y - activeBackdrop.rootOffset.y
                val ok = GlassApi33Bridge.prepareDirectShader(
                    cache = cache,
                    bgShader = directBgShader,
                    bgSize = activeBackdrop.staticShaderSize,
                    dx = dx,
                    dy = dy,
                    widthPx = w,
                    heightPx = h,
                    tlRadiusPx = tlR,
                    trRadiusPx = trR,
                    brRadiusPx = brR,
                    blRadiusPx = blR,
                    refractionHeightPx = refHeightPx,
                    refractionAmountPx = refAmountPx,
                    dispersion = effDispersion,
                    brightGuard = if (palette.isLight) 0.0f else 0.36f,
                )
                clipPath(cache.cachedPath) {
                    if (ok) {
                        drawIntoCanvas { canvas ->
                            canvas.nativeCanvas.drawRect(0f, 0f, w, h, cache.directPaint)
                        }
                    } else {
                        drawRect(color = frostedBaseColor)
                    }
                    if (heroVeilColor.alpha > 0.005f) {
                        drawRect(color = heroVeilColor)
                    }
                    if (accentGlow != Color.Unspecified) {
                        drawRect(color = accentGlow.copy(alpha = 0.08f))
                    }
                    drawRect(brush = sheenBrush)
                }
            } else if (canLiveRefract) {
                // Read transformKey inside draw scope so parent scale/rotation/3D-tilt slider drags
                // immediately re-record the exact inverse-projected backdrop into glassLayer.
                val observedTransformHash = transformKey?.hashCode() ?: 0
                if (observedTransformHash == Int.MIN_VALUE && w < 0f) {
                    drawContent()
                    return@drawWithContent
                }
                val preBlurred = activeBackdrop.preBlurredLayer
                val usePreBlurred = activeBackdrop.isPreBlurred &&
                    preBlurred != null &&
                    !iosGlassOptics &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                val sourceLayer = if (usePreBlurred) {
                    preBlurred
                } else {
                    activeBackdrop.graphicsLayer
                }
                val elementPos = screenOffsetProvider?.invoke() ?: cache.elementOffset
                val dx = elementPos.x - activeBackdrop.rootOffset.x
                val dy = elementPos.y - activeBackdrop.rootOffset.y
                val padPx = if (usePreBlurred) {
                    ceil((refAmountPx * 1.15f + 8f).toDouble()).toInt().coerceIn(24, 52)
                } else {
                    ceil(max(blurPx * 1.5f, refAmountPx * 2.2f).toDouble()).toInt().coerceIn(24, 112)
                }
                val padF = padPx.toFloat()
                val rawPaddedW = (intSize.width + 2 * padPx).coerceAtLeast(1)
                val rawPaddedH = (intSize.height + 2 * padPx).coerceAtLeast(1)
                // Pool GPU FBO allocation dimensions across morph animations (zero per-frame FBO
                // reallocations during expand/collapse, shrinking once after settling for low fill-rate).
                val bucketW = ((rawPaddedW + 63) and 63.inv()).coerceAtLeast(64)
                val bucketH = ((rawPaddedH + 63) and 63.inv()).coerceAtLeast(64)
                if (cache.allocW == 0 || cache.allocH == 0) {
                    cache.allocW = bucketW
                    cache.allocH = bucketH
                    cache.peakAllocW = bucketW
                    cache.peakAllocH = bucketH
                    cache.shrinkStableFrames = 0
                } else if (bucketW > cache.allocW || bucketH > cache.allocH) {
                    cache.peakAllocW = max(cache.peakAllocW, bucketW)
                    cache.peakAllocH = max(cache.peakAllocH, bucketH)
                    cache.allocW = max(bucketW, cache.peakAllocW)
                    cache.allocH = max(bucketH, cache.peakAllocH)
                    cache.shrinkStableFrames = 0
                } else if (bucketW < cache.allocW || bucketH < cache.allocH) {
                    if (cache.lastSize == intSize) {
                        cache.shrinkStableFrames++
                        if (cache.shrinkStableFrames >= 6) {
                            cache.allocW = bucketW
                            cache.allocH = bucketH
                            cache.shrinkStableFrames = 0
                        }
                    } else {
                        cache.shrinkStableFrames = 0
                    }
                } else {
                    cache.shrinkStableFrames = 0
                }
                val paddedW = cache.allocW.coerceAtLeast(rawPaddedW)
                val paddedH = cache.allocH.coerceAtLeast(rawPaddedH)

                var usePoly = false
                var quadChanged = false
                if (compensateParentTransform && screenOffsetProvider == null) {
                    val childCoords = cache.lastCoords?.takeIf { it.isAttached }
                    if (childCoords != null) {
                        val srcCoords = activeBackdrop.sourceCoords?.takeIf { it.isAttached }
                        val p0: Offset
                        val p1: Offset
                        val p2: Offset
                        val p3: Offset
                        if (srcCoords != null) {
                            p0 = srcCoords.localPositionOf(childCoords, Offset(0f, 0f))
                            p1 = srcCoords.localPositionOf(childCoords, Offset(w, 0f))
                            p2 = srcCoords.localPositionOf(childCoords, Offset(w, h))
                            p3 = srcCoords.localPositionOf(childCoords, Offset(0f, h))
                        } else {
                            val bgRoot = activeBackdrop.rootOffset
                            p0 = childCoords.localToRoot(Offset(0f, 0f)) - bgRoot
                            p1 = childCoords.localToRoot(Offset(w, 0f)) - bgRoot
                            p2 = childCoords.localToRoot(Offset(w, h)) - bgRoot
                            p3 = childCoords.localToRoot(Offset(0f, h)) - bgRoot
                        }
                        val srcQ = cache.srcQuadBuf
                        srcQ[0] = p0.x; srcQ[1] = p0.y
                        srcQ[2] = p1.x; srcQ[3] = p1.y
                        srcQ[4] = p2.x; srcQ[5] = p2.y
                        srcQ[6] = p3.x; srcQ[7] = p3.y
                        val dstQ = cache.dstQuadBuf
                        dstQ[0] = padF; dstQ[1] = padF
                        dstQ[2] = padF + w; dstQ[3] = padF
                        dstQ[4] = padF + w; dstQ[5] = padF + h
                        dstQ[6] = padF; dstQ[7] = padF + h
                        cache.invMatrix.reset()
                        if (cache.invMatrix.setPolyToPoly(srcQ, 0, dstQ, 0, 4)) {
                            usePoly = true
                            for (k in 0 until 8) {
                                val prev = cache.lastQuad[k]
                                if (prev.isNaN() || abs(prev - srcQ[k]) > 0.35f) {
                                    quadChanged = true
                                    break
                                }
                            }
                        }
                    }
                }

                val bMinX: Float
                val bMinY: Float
                val bMaxX: Float
                val bMaxY: Float
                if (usePoly) {
                    val bgW = activeBackdrop.contentSize.width.toFloat()
                    val bgH = activeBackdrop.contentSize.height.toFloat()
                    val bgC = cache.bgCornerBuf
                    bgC[0] = 0f; bgC[1] = 0f
                    bgC[2] = bgW; bgC[3] = 0f
                    bgC[4] = bgW; bgC[5] = bgH
                    bgC[6] = 0f; bgC[7] = bgH
                    cache.invMatrix.mapPoints(bgC)
                    bMinX = (max(bgC[0], bgC[6]) + 2f).coerceIn(1f, paddedW - 2f)
                    bMinY = (max(bgC[1], bgC[3]) + 2f).coerceIn(1f, paddedH - 2f)
                    bMaxX = (min(bgC[2], bgC[4]) - 2f).coerceIn(bMinX + 1f, paddedW - 1f)
                    bMaxY = (min(bgC[5], bgC[7]) - 2f).coerceIn(bMinY + 1f, paddedH - 1f)
                } else {
                    bMinX = (padF - dx + 2f).coerceIn(1f, paddedW - 2f)
                    bMinY = (padF - dy + 2f).coerceIn(1f, paddedH - 2f)
                    bMaxX = (padF - dx + activeBackdrop.contentSize.width.toFloat() - 2f).coerceIn(bMinX + 1f, paddedW - 1f)
                    bMaxY = (padF - dy + activeBackdrop.contentSize.height.toFloat() - 2f).coerceIn(bMinY + 1f, paddedH - 1f)
                }

                val bTol = if (usePoly) 0.5f else 2f
                val effectDirty = cache.cachedEffect == null ||
                    cache.lastSize != intSize ||
                    cache.lastAllocW != paddedW ||
                    cache.lastAllocH != paddedH ||
                    cache.lastPadPx != padPx ||
                    abs(cache.lastBMinX - bMinX) > bTol ||
                    abs(cache.lastBMinY - bMinY) > bTol ||
                    abs(cache.lastBMaxX - bMaxX) > bTol ||
                    abs(cache.lastBMaxY - bMaxY) > bTol ||
                    abs(cache.lastRadiusPx - radiusPx) > 0.25f ||
                    abs(cache.lastTlRadiusPx - tlR) > 0.25f ||
                    abs(cache.lastTrRadiusPx - trR) > 0.25f ||
                    abs(cache.lastBrRadiusPx - brR) > 0.25f ||
                    abs(cache.lastBlRadiusPx - blR) > 0.25f ||
                    abs(cache.lastBlurPx - blurPx) > 0.35f ||
                    abs(cache.lastSaturation - saturation) > 0.02f ||
                    abs(cache.lastRefractionHeightPx - refHeightPx) > 0.25f ||
                    abs(cache.lastRefractionAmountPx - refAmountPx) > 0.25f ||
                    abs(cache.lastDispersion - effDispersion) > 0.02f ||
                    cache.lastSharpDiagonals != sharpDiagonals ||
                    cache.lastIosOptics != iosGlassOptics ||
                    cache.lastSkipPreBlur != usePreBlurred ||
                    cache.lastLightMode != palette.isLight

                if (effectDirty) {
                    cache.lastSize = intSize
                    cache.lastAllocW = paddedW
                    cache.lastAllocH = paddedH
                    cache.lastPadPx = padPx
                    cache.lastBMinX = bMinX
                    cache.lastBMinY = bMinY
                    cache.lastBMaxX = bMaxX
                    cache.lastBMaxY = bMaxY
                    cache.lastRadiusPx = radiusPx
                    cache.lastTlRadiusPx = tlR
                    cache.lastTrRadiusPx = trR
                    cache.lastBrRadiusPx = brR
                    cache.lastBlRadiusPx = blR
                    cache.lastBlurPx = blurPx
                    cache.lastSaturation = saturation
                    cache.lastRefractionHeightPx = refHeightPx
                    cache.lastRefractionAmountPx = refAmountPx
                    cache.lastDispersion = effDispersion
                    cache.lastSharpDiagonals = sharpDiagonals
                    cache.lastIosOptics = iosGlassOptics
                    cache.lastSkipPreBlur = usePreBlurred
                    cache.lastLightMode = palette.isLight
                    cache.cachedEffect = GlassApi31Bridge.buildEffect(
                        cache = cache,
                        paddedWidthPx = paddedW.toFloat(),
                        paddedHeightPx = paddedH.toFloat(),
                        backdropMinX = bMinX,
                        backdropMinY = bMinY,
                        backdropMaxX = bMaxX,
                        backdropMaxY = bMaxY,
                        widthPx = w,
                        heightPx = h,
                        padPx = padF,
                        tlRadiusPx = tlR,
                        trRadiusPx = trR,
                        brRadiusPx = brR,
                        blRadiusPx = blR,
                        blurPx = blurPx,
                        saturation = saturation,
                        refractionHeightPx = refHeightPx,
                        refractionAmountPx = refAmountPx,
                        dispersion = effDispersion,
                        sharpDiagonals = sharpDiagonals,
                        iosOptics = iosGlassOptics,
                        skipPreBlur = usePreBlurred,
                        brightGuard = if (palette.isLight) 0.0f else 0.42f,
                    )
                }

                val recordNeeded = effectDirty ||
                    cache.lastRecordedVersion != activeBackdrop.version ||
                    cache.lastUsedPoly != usePoly ||
                    (if (usePoly) quadChanged else (abs(cache.lastDx - dx) > 0.5f || abs(cache.lastDy - dy) > 0.5f))
                if (recordNeeded) {
                    cache.lastRecordedVersion = activeBackdrop.version
                    cache.lastUsedPoly = usePoly
                    cache.lastDx = dx
                    cache.lastDy = dy
                    if (usePoly) {
                        for (k in 0 until 8) cache.lastQuad[k] = cache.srcQuadBuf[k]
                    }
                    glassLayer.clip = true
                    if (Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2) {
                        // API 31-32 HWUI (notably emulator/GLES drivers) can cache stale blur FBOs
                        // unless the RenderEffect reference is cleared before assigning and re-recording.
                        glassLayer.renderEffect = null
                    }
                    glassLayer.renderEffect = cache.cachedEffect
                    glassLayer.record(size = IntSize(paddedW, paddedH)) {
                        // Solid canvas anchor ensures blur & lens bezel sampling NEVER touch alpha=0 pixels.
                        drawRect(color = palette.canvas)
                        if (usePoly) {
                            drawContext.canvas.save()
                            drawContext.canvas.nativeCanvas.concat(cache.invMatrix)
                            drawLayer(sourceLayer)
                            drawContext.canvas.restore()
                        } else {
                            translate(left = padF - dx, top = padF - dy) {
                                drawLayer(sourceLayer)
                            }
                        }
                    }
                }

                clipPath(cache.cachedPath) {
                    translate(left = -padF, top = -padF) {
                        drawLayer(glassLayer)
                    }
                    if (heroVeilColor.alpha > 0.005f) {
                        drawRect(color = heroVeilColor)
                    }
                    if (accentGlow != Color.Unspecified) {
                        drawRect(color = accentGlow.copy(alpha = 0.08f))
                    }
                    drawRect(brush = sheenBrush)
                }
            } else {
                val blurredImg = if (isHero) activeBackdrop?.legacyBlurredBitmap else null
                if (blurredImg != null &&
                    activeBackdrop != null &&
                    activeBackdrop.contentSize.width >= 4 &&
                    activeBackdrop.contentSize.height >= 4
                ) {
                    val elementPos = screenOffsetProvider?.invoke() ?: cache.elementOffset
                    val dx = elementPos.x - activeBackdrop.rootOffset.x
                    val dy = elementPos.y - activeBackdrop.rootOffset.y
                    val bgW = activeBackdrop.contentSize.width.toFloat().coerceAtLeast(1f)
                    val bgH = activeBackdrop.contentSize.height.toFloat().coerceAtLeast(1f)
                    val imgW = blurredImg.width.coerceAtLeast(1)
                    val imgH = blurredImg.height.coerceAtLeast(1)
                    val srcX = (dx * imgW / bgW).roundToInt().coerceIn(0, imgW - 1)
                    val srcY = (dy * imgH / bgH).roundToInt().coerceIn(0, imgH - 1)
                    val srcW = (w * imgW / bgW).roundToInt().coerceIn(1, imgW - srcX)
                    val srcH = (h * imgH / bgH).roundToInt().coerceIn(1, imgH - srcY)
                    clipPath(cache.cachedPath) {
                        drawImage(
                            image = blurredImg,
                            srcOffset = IntOffset(srcX, srcY),
                            srcSize = IntSize(srcW, srcH),
                            dstOffset = IntOffset.Zero,
                            dstSize = intSize,
                            filterQuality = FilterQuality.High,
                        )
                        drawRect(color = legacyBlurredSheetVeil)
                        if (accentGlow != Color.Unspecified) {
                            drawRect(color = accentGlow.copy(alpha = 0.09f))
                        }
                        drawRect(brush = sheenBrush)
                    }
                } else if (isHero) {
                    // Rich Frosted Acrylic Glass when scrolling on API 28-30 (prevents underlying text bleed-through).
                    clipPath(cache.cachedPath) {
                        drawRect(color = legacyHeroAcrylicBase)
                        drawRect(
                            color = (if (accentGlow != Color.Unspecified) accentGlow else palette.accent)
                                .copy(alpha = if (palette.isLight) 0.05f else 0.08f),
                        )
                        drawRect(brush = sheenBrush)
                    }
                } else {
                    // Frosted panel card on Aurora / blurred sheet surface.
                    clipPath(cache.cachedPath) {
                        drawRect(color = frostedBaseColor)
                        if (accentGlow != Color.Unspecified) {
                            drawRect(color = accentGlow.copy(alpha = 0.12f))
                        }
                        drawRect(brush = sheenBrush)
                    }
                }
            }

            clipPath(cache.cachedPath) {
                this@drawWithContent.drawContent()
            }

            // Crisp 45-degree specular rim highlight drawn AFTER content so child backgrounds never hide it.
            val useApi33Rim = useShaderRim && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            val rimBrush = if (useApi33Rim) {
                cache.cachedRimBrush ?: rimStrokeBrush
            } else {
                rimStrokeBrush
            }
            val rimBlend = if (!palette.isLight && useApi33Rim) {
                BlendMode.Plus
            } else {
                BlendMode.SrcOver
            }
            if (shapeOverride != null) {
                drawPath(
                    path = cache.cachedRimPath,
                    brush = rimBrush,
                    style = Stroke(width = rimStrokePx),
                    blendMode = rimBlend,
                )
            } else {
                drawRoundRect(
                    brush = rimBrush,
                    topLeft = Offset(inset, inset),
                    size = Size((w - rimStrokePx).coerceAtLeast(0f), (h - rimStrokePx).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(
                        (radiusPx - inset).coerceAtLeast(0f),
                        (radiusPx - inset).coerceAtLeast(0f),
                    ),
                    style = Stroke(width = rimStrokePx),
                    blendMode = rimBlend,
                )
            }
        }
        .clip(shape)
}

@Stable
internal class FerricSheetEntry(
    onDismiss: () -> Unit,
    coverShade: CoverShadeColors,
    content: @Composable ColumnScope.() -> Unit,
) {
    var onDismiss by mutableStateOf(onDismiss)
    var coverShade by mutableStateOf(coverShade)
    var content by mutableStateOf(content)
    var requestClose: (() -> Unit)? = null
}

/**
 * In-window bottom sheet stack manager enabling every sheet across the app to render as a genuine
 * AGSL optical Liquid Glass lens over the active window backdrop without Dialog window boundaries.
 */
@Stable
class FerricSheetHostState internal constructor() {
    internal val entries = mutableStateListOf<FerricSheetEntry>()
    val hasActiveSheets: Boolean get() = entries.isNotEmpty()

    internal fun add(entry: FerricSheetEntry) {
        if (!entries.contains(entry)) {
            entries.add(entry)
        }
    }

    internal fun remove(entry: FerricSheetEntry) {
        entries.remove(entry)
    }
}

val LocalFerricSheetHost = compositionLocalOf<FerricSheetHostState?> { null }

@Composable
fun rememberFerricSheetHostState(): FerricSheetHostState = remember { FerricSheetHostState() }

/**
 * Renders active sheets in the same Activity window above [sheetBackdrop], giving every bottom
 * sheet genuine Home-Pill AGSL blur, convex-lens bevel refraction, and diagonal chromatic dispersion.
 */
@Composable
fun FerricSheetPortalOverlay(
    host: FerricSheetHostState,
    sheetBackdrop: FerricBackdropState,
) {
    if (!host.hasActiveSheets) return

    val palette = LocalFerricPalette.current
    BackHandler(enabled = host.hasActiveSheets) {
        host.entries.lastOrNull()?.let { top ->
            top.requestClose?.invoke() ?: top.onDismiss()
        }
    }

    LegacyStaticBackdropBlurEffect(
        backdrop = sheetBackdrop,
        enabled = palette.isLiquidGlass,
        debounceMs = 80L,
        blurRadius = 9,
        saturation = 1.38f,
    )

    Box(modifier = Modifier.fillMaxSize()) {
        val lastIdx = host.entries.lastIndex
        host.entries.forEachIndexed { idx, entry ->
            key(entry) {
                FerricSheetWindowItem(
                    entry = entry,
                    sheetBackdrop = sheetBackdrop,
                    palette = palette,
                    isTopSheet = idx == lastIdx,
                )
            }
        }
    }
}

@Composable
private fun FerricSheetWindowItem(
    entry: FerricSheetEntry,
    sheetBackdrop: FerricBackdropState,
    palette: FerricVisualPalette,
    isTopSheet: Boolean,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val screenHeightPx = with(density) { config.screenHeightDp.dp.toPx() }.coerceAtLeast(1200f)
    val maxSheetHeight = (config.screenHeightDp * 0.88f).dp
    val dismissThresholdPx = with(density) { 88.dp.toPx() }
    val maxRubberPullPx = with(density) { 14.dp.toPx() }
    val initialOffsetPx = min(screenHeightPx * 0.44f, with(density) { 420.dp.toPx() })

    val offsetY = remember(entry) { Animatable(initialOffsetPx) }
    val scrimAlpha = remember(entry) { Animatable(0f) }
    val sheetScale = remember(entry) { Animatable(0.955f) }
    var sheetHeightPx by remember(entry) { mutableFloatStateOf(screenHeightPx * 0.60f) }
    var isClosing by remember(entry) { mutableStateOf(false) }
    var isDraggingSheet by remember(entry) { mutableStateOf(false) }

    val dismissAnimated: (Float) -> Unit = remember(entry) {
        { velocityY ->
            if (!isClosing) {
                isClosing = true
                isDraggingSheet = false
                val durMs = if (velocityY > 1400f) 200 else 280
                scope.launch {
                    coroutineScope {
                        launch {
                            offsetY.animateTo(
                                targetValue = sheetHeightPx + 120f,
                                animationSpec = tween(durMs, easing = FastOutLinearInEasing),
                                initialVelocity = velocityY.coerceAtLeast(0f),
                            )
                        }
                        launch {
                            sheetScale.animateTo(
                                targetValue = 0.96f,
                                animationSpec = tween(durMs, easing = FerricEaseOut),
                            )
                        }
                        launch { scrimAlpha.animateTo(0f, tween(durMs, easing = FerricEaseOut)) }
                    }
                    entry.onDismiss()
                }
            }
        }
    }
    SideEffect { entry.requestClose = { dismissAnimated(0f) } }

    LaunchedEffect(entry) {
        coroutineScope {
            launch { offsetY.animateTo(0f, FerricSheetSpring) }
            launch { sheetScale.animateTo(1f, FerricSheetSpring) }
            launch { scrimAlpha.animateTo(1f, tween(durationMillis = 360, easing = FerricEaseOut)) }
        }
    }

    val applyDragDelta: (Float) -> Float = remember(entry, maxRubberPullPx) {
        { deltaY ->
            if (isClosing) {
                0f
            } else {
                isDraggingSheet = true
                val cur = offsetY.value
                val next = if (cur + deltaY < 0f) {
                    (cur + deltaY * 0.16f).coerceIn(-maxRubberPullPx, 0f)
                } else {
                    cur + deltaY
                }
                val consumed = next - cur
                if (consumed != 0f) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        offsetY.snapTo(next)
                    }
                }
                if (deltaY < 0f && cur <= 0f) deltaY else consumed
            }
        }
    }

    val releaseDrag: (Float) -> Unit = remember(entry) {
        { velocityY ->
            isDraggingSheet = false
            if (!isClosing && offsetY.value != 0f) {
                if (offsetY.value > dismissThresholdPx || (offsetY.value > 24f && velocityY > 650f)) {
                    dismissAnimated(velocityY)
                } else {
                    scope.launch {
                        offsetY.animateTo(
                            targetValue = 0f,
                            animationSpec = FerricSheetSpring,
                            initialVelocity = velocityY,
                        )
                    }
                }
            }
        }
    }

    val nestedScrollConnection = remember(entry) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (isClosing || available.y >= 0f || offsetY.value <= 0f) return Offset.Zero
                return Offset(0f, applyDragDelta(available.y))
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (isClosing || source != NestedScrollSource.UserInput || available.y <= 0f) {
                    return Offset.Zero
                }
                return Offset(0f, applyDragDelta(available.y))
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (offsetY.value <= 0f) return Velocity.Zero
                releaseDrag(available.y)
                return available
            }
        }
    }

    val sheetCorner = 28.dp
    val solidShape = RoundedCornerShape(topStart = sheetCorner, topEnd = sheetCorner)
    val liquidShape = RoundedCornerShape(sheetCorner)
    val dismissInteraction = remember { MutableInteractionSource() }
    var sheetRestOffset by remember(entry) { mutableStateOf(Offset.Zero) }
    val legacySheetScrim = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) 0.28f else 0.10f
    val scrimMaxAlpha = if (palette.isLiquidGlass) legacySheetScrim else 0.44f
    val handleWidth by animateDpAsState(
        targetValue = if (isDraggingSheet) 58.dp else 42.dp,
        animationSpec = tween(durationMillis = 260, easing = FerricEaseOut),
        label = "sheet_handle_width",
    )

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Sharp unblurred underlying screen softly dimmed behind the optical glass lens
        Box(
            modifier = Modifier
                .fillMaxSize()
                .blockUnderlyingTouches()
                .drawBehind {
                    drawRect(Color.Black.copy(alpha = scrimMaxAlpha * scrimAlpha.value))
                }
                .clickable(
                    interactionSource = dismissInteraction,
                    indication = null,
                    onClick = { dismissAnimated(0f) },
                ),
        )

        // 2. Floating Bottom Sheet Portal Container (outer box measures true rest coords without transform)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = if (palette.isLiquidGlass) 8.dp else 0.dp)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = if (palette.isLiquidGlass) 8.dp else 0.dp)
                .heightIn(max = maxSheetHeight)
                .then(
                    if (isTopSheet) {
                        Modifier.reportSeasonalLedge(
                            id = "sheet_card",
                            cornerRadius = sheetCorner,
                            yOffsetProvider = {
                                val curY = offsetY.value
                                val dragFrac = (curY / sheetHeightPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                val sc = sheetScale.value * (1f - dragFrac * 0.022f)
                                curY + sheetHeightPx * (1f - sc) * 0.5f
                            },
                            alphaProvider = { if (isClosing) 0f else scrimAlpha.value },
                        )
                    } else {
                        Modifier
                    },
                )
                .onGloballyPositioned { coords ->
                    sheetRestOffset = coords.positionInRoot()
                }
                .onSizeChanged { if (it.height > 0) sheetHeightPx = it.height.toFloat() },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        val curY = offsetY.value
                        translationY = curY
                        val dragFrac = (curY / sheetHeightPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val sc = sheetScale.value * (1f - dragFrac * 0.022f)
                        scaleX = sc
                        scaleY = sc
                    }
                    .nestedScroll(nestedScrollConnection)
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { dy -> applyDragDelta(dy) },
                        onDragStopped = { velocityY -> releaseDrag(velocityY) },
                    )
                    .blockUnderlyingTouches(),
            ) {
                // Layer A: Single-pass Optical Liquid Glass shell (0 redraws when scrolling sheet lists)
                if (palette.isLiquidGlass) {
                    CompositionLocalProvider(LocalBackdropState provides sheetBackdrop) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .ferricLiquidGlass(
                                    cornerRadius = sheetCorner,
                                    blurRadius = 2.6.dp,
                                    refractionHeight = 38.dp,
                                    refractionAmount = 36.dp,
                                    chromaticDispersion = 0.0f,
                                    saturation = 1.24f,
                                    veilScale = 0.44f,
                                    alwaysGlass = true,
                                    tier = GlassTier.HERO_LENS,
                                    screenOffsetProvider = {
                                        Offset(
                                            x = sheetRestOffset.x,
                                            y = sheetRestOffset.y + offsetY.value,
                                        )
                                    },
                                ),
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clip(solidShape)
                            .background(palette.surface)
                            .border(1.dp, palette.border, solidShape),
                    )
                }

                // Layer B: Sheet Handle + Body Content isolated cleanly over the Liquid Glass lens
                CompositionLocalProvider(LocalBackdropState provides null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(if (palette.isLiquidGlass) liquidShape else solidShape),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp, bottom = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(handleWidth)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (palette.isLiquidGlass && !palette.isLight) {
                                            Color.White.copy(alpha = if (isDraggingSheet) 0.86f else 0.62f)
                                        } else {
                                            palette.textSecondary.copy(alpha = if (isDraggingSheet) 0.72f else 0.45f)
                                        },
                                    ),
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth(),
                        ) {
                            entry.content(this)
                        }
                        if (palette.isLiquidGlass) {
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Optical Liquid Glass bottom sheet container matching the Home pill's AGSL refraction, blur, and
 * chromatic dispersion when hosted inside [LocalFerricSheetHost]. Falls back cleanly to Material
 * [ModalBottomSheet] outside the main Activity tree.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FerricModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    coverShade: CoverShadeColors = CoverShadeColors(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalFerricSheetHost.current
    if (host != null) {
        val entry = remember {
            FerricSheetEntry(
                onDismiss = onDismissRequest,
                coverShade = coverShade,
                content = content,
            )
        }
        SideEffect {
            entry.onDismiss = onDismissRequest
            entry.coverShade = coverShade
            entry.content = content
        }
        DisposableEffect(host, entry) {
            host.add(entry)
            onDispose { host.remove(entry) }
        }
        return
    }

    val palette = LocalFerricPalette.current
    if (!palette.isLiquidGlass) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            containerColor = palette.surface,
            content = content,
        )
        return
    }

    val opacityNorm = palette.glassOpacity.coerceIn(0.15f, 0.95f)
    val context = androidx.compose.ui.platform.LocalContext.current
    val windowBlurActive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        GlassApi31Bridge.isCrossWindowBlurEnabled(context)
    val sheetBgAlpha = if (!windowBlurActive) {
        (0.88f + opacityNorm * 0.08f).coerceIn(0.88f, 0.96f)
    } else {
        (0.26f + opacityNorm * 0.22f).coerceIn(0.24f, 0.52f)
    }
    val sheetBgBase = if (palette.isLight) {
        lerp(Color(0xFFF6F1E6), coverShade.glassTint, 0.08f)
    } else {
        lerp(Color(0xFF0E121D), coverShade.glassTint, 0.26f)
    }
    val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        scrimColor = Color.Black.copy(alpha = if (windowBlurActive) 0.14f else 0.42f),
        dragHandle = null,
    ) {
        val view = LocalView.current
        SideEffect {
            if (windowBlurActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (window != null) {
                    GlassApi31Bridge.applyWindowBlur(window, 76, dimAmount = 0.16f)
                }
            }
        }

        Surface(
            shape = sheetShape,
            color = Color.Transparent,
            border = BorderStroke(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (palette.isLight) 0.85f else 0.50f),
                        Color.White.copy(alpha = 0.14f),
                        Color.Transparent,
                    ),
                ),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(sheetShape),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(sheetBgBase.copy(alpha = sheetBgAlpha)),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    coverShade.accent.copy(alpha = 0.14f),
                                    coverShade.orb1.copy(alpha = 0.14f),
                                    Color.Transparent,
                                ),
                                center = Offset(220f, 140f),
                                radius = 900f,
                            ),
                        ),
                )
                CompositionLocalProvider(LocalBackdropState provides null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp, bottom = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (!palette.isLight) {
                                            Color.White.copy(alpha = 0.56f)
                                        } else {
                                            palette.textSecondary.copy(alpha = 0.45f)
                                        },
                                    ),
                            )
                        }
                        content()
                    }
                }
            }
        }
    }
}

/**
 * Translucent crystal Liquid Glass selection pill replacing solid opaque Material FilterChips
 * across Equalizer, DSP, and Theme Studio controls.
 */
@Composable
fun FerricChoicePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    val haptic = LocalHapticFeedback.current
    val animSpec = remember { tween<Color>(durationMillis = 200, easing = FerricEaseOut) }
    val bgColor by animateColorAsState(
        targetValue = if (selected) {
            palette.accent
        } else if (palette.isLiquidGlass && !palette.isLight) {
            Color.White.copy(alpha = 0.08f)
        } else {
            palette.elevated
        },
        animationSpec = animSpec,
        label = "choice_pill_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) palette.accent else palette.border,
        animationSpec = animSpec,
        label = "choice_pill_border",
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) {
            palette.onAccent
        } else {
            palette.textPrimary
        },
        animationSpec = animSpec,
        label = "choice_pill_text",
    )
    val pillShape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .height(34.dp)
            .ferricPressableScale(0.95f)
            .clip(pillShape)
            .background(bgColor)
            .border(1.dp, borderColor, pillShape)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Slim precision slider (4 dp capsule track + 14 dp thumb) avoiding bulky Material3 Expressive bars.
 */
@Composable
fun FerricSlimSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val thumbRPx = with(density) { 7.dp.toPx() }
    val currentOnChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    var trackWidthPx by remember { mutableIntStateOf(1) }
    var isDragging by remember { mutableStateOf(false) }
    val thumbScale by animateFloatAsState(
        targetValue = if (isDragging) 1.32f else 1.0f,
        animationSpec = FerricTapSpring,
        label = "slider_thumb_scale",
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.24f else 0f,
        animationSpec = tween(durationMillis = 160, easing = FerricEaseOut),
        label = "slider_halo_alpha",
    )

    fun computeForX(x: Float): Float {
        val usable = (trackWidthPx.toFloat() - thumbRPx * 2f).coerceAtLeast(1f)
        var f = ((x - thumbRPx) / usable).coerceIn(0f, 1f)
        if (steps > 0) {
            val segments = steps + 1
            f = kotlin.math.round(f * segments) / segments
        }
        return valueRange.start + f * span
    }

    val inactiveTrack = if (palette.isLiquidGlass && !palette.isLight) {
        Color.White.copy(alpha = 0.22f)
    } else {
        palette.border
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
            .pointerInput(valueRange, steps, thumbRPx) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var lockedHorizontal = false
                    var lastEmitted = Float.NaN
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed || event.changes.none { it.pressed }) {
                                if (lockedHorizontal) {
                                    currentOnFinished?.invoke()
                                } else if (change != null && !change.isConsumed) {
                                    // Clean stationary tap without vertical scroll -> seek to tapped point
                                    val tapDx = abs(change.position.x - down.position.x)
                                    val tapDy = abs(change.position.y - down.position.y)
                                    if (tapDx <= touchSlop && tapDy <= touchSlop) {
                                        change.consume()
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        currentOnChange(computeForX(change.position.x))
                                        currentOnFinished?.invoke()
                                    }
                                }
                                break
                            }
                            if (!lockedHorizontal) {
                                if (change.isConsumed) {
                                    // Parent vertical scroll container already claimed this gesture
                                    break
                                }
                                val dx = abs(change.position.x - down.position.x)
                                val dy = abs(change.position.y - down.position.y)
                                val horizSlop = (touchSlop * 0.48f).coerceAtLeast(4f)
                                if (dy > touchSlop && dy >= dx * 1.15f) {
                                    // Vertical scroll intent: release immediately without consuming so parent scrolls smoothly
                                    break
                                }
                                if (dx > horizSlop && dx >= dy * 1.10f) {
                                    lockedHorizontal = true
                                    isDragging = true
                                    change.consume()
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val out = computeForX(change.position.x)
                                    lastEmitted = out
                                    currentOnChange(out)
                                }
                            } else {
                                change.consume()
                                val out = computeForX(change.position.x)
                                if (lastEmitted.isNaN() || abs(out - lastEmitted) > 1e-4f) {
                                    if (steps > 0) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    lastEmitted = out
                                    currentOnChange(out)
                                }
                            }
                        }
                    } finally {
                        isDragging = false
                    }
                }
            },
    ) {
        val midY = size.height * 0.5f
        val baseThumbR = 7.dp.toPx()
        val thumbR = baseThumbR * thumbScale
        val usableW = (size.width - baseThumbR * 2f).coerceAtLeast(1f)
        val thumbX = baseThumbR + frac * usableW
        val strokePx = 4.dp.toPx()

        drawLine(
            color = inactiveTrack,
            start = Offset(baseThumbR, midY),
            end = Offset(size.width - baseThumbR, midY),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = palette.accent,
            start = Offset(baseThumbR, midY),
            end = Offset(thumbX, midY),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )
        if (haloAlpha > 0.01f) {
            drawCircle(
                color = palette.accent.copy(alpha = haloAlpha),
                radius = thumbR * 1.65f,
                center = Offset(thumbX, midY),
            )
        }
        drawCircle(
            color = Color.Black.copy(alpha = 0.28f),
            radius = thumbR + 1.5f,
            center = Offset(thumbX, midY + 1f),
        )
        drawCircle(
            color = palette.accent,
            radius = thumbR,
            center = Offset(thumbX, midY),
        )
    }
}

/**
 * Pre-compiles AGSL RuntimeShaders off the UI critical scroll path so Skia shader compilation
 * never causes first-scroll frame drops.
 */
fun prewarmGlassShaders() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    GlassApi33Bridge.prewarm()
}

/**
 * Applies native API 31+ cross-window blur and softened scrim dim to Material3 AlertDialogs
 * when Liquid Glass theme is active so dialogs never appear as dark opaque bricks.
 */
@Composable
fun FerricLiquidDialogWindow() {
    val palette = LocalFerricPalette.current
    if (!palette.isLiquidGlass || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window
        if (window != null) {
            GlassApi31Bridge.applyWindowBlur(window, 56, dimAmount = if (palette.isLight) 0.12f else 0.18f)
        }
    }
}

/**
 * Seals overlays against pointer passthrough onto underlying siblings without consuming DOWN or
 * pre-slop MOVE events, preserving nested scroll containers, drag handles, and sliders intact.
 */
fun Modifier.blockUnderlyingTouches(): Modifier = pointerInput(Unit) {
    detectTapGestures(onTap = {})
}

internal sealed interface FerricPopupPlacement {
    data object Centered : FerricPopupPlacement
    data class Anchored(val anchorOffset: Offset, val anchorSize: IntSize) : FerricPopupPlacement
}

@Stable
internal class FerricDialogEntry(
    onDismiss: () -> Unit,
    placement: FerricPopupPlacement,
    cornerRadius: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    var onDismiss by mutableStateOf(onDismiss)
    var placement by mutableStateOf(placement)
    var cornerRadius by mutableStateOf(cornerRadius)
    var content by mutableStateOf(content)
}

/**
 * In-window Liquid Glass dialog & anchored popup-menu stack so every AlertDialog and DropdownMenu
 * renders inside the Activity window over the live 1:1 AGSL backdrop — giving identical Home-Pill
 * convex lens refraction, blur, chromatic dispersion, and specular rim highlights.
 */
@Stable
class FerricDialogHostState internal constructor() {
    internal val entries = mutableStateListOf<FerricDialogEntry>()
    val hasActivePopups: Boolean get() = entries.isNotEmpty()

    internal fun add(entry: FerricDialogEntry) {
        if (!entries.contains(entry)) {
            entries.add(entry)
        }
    }

    internal fun remove(entry: FerricDialogEntry) {
        entries.remove(entry)
    }
}

val LocalFerricDialogHost = compositionLocalOf<FerricDialogHostState?> { null }

@Composable
fun rememberFerricDialogHostState(): FerricDialogHostState = remember { FerricDialogHostState() }

@Composable
fun FerricDialogPortalOverlay(
    host: FerricDialogHostState,
    backdrop: FerricBackdropState?,
) {
    if (!host.hasActivePopups) return

    val palette = LocalFerricPalette.current
    BackHandler(enabled = host.hasActivePopups) {
        host.entries.lastOrNull()?.onDismiss?.invoke()
    }

    LegacyStaticBackdropBlurEffect(
        backdrop = backdrop,
        enabled = palette.isLiquidGlass,
        debounceMs = 60L,
        blurRadius = 9,
        saturation = 1.38f,
    )

    Box(modifier = Modifier.fillMaxSize()) {
        host.entries.forEach { entry ->
            key(entry) {
                FerricDialogWindowItem(
                    entry = entry,
                    backdrop = backdrop,
                    palette = palette,
                )
            }
        }
    }
}

@Composable
private fun FerricDialogWindowItem(
    entry: FerricDialogEntry,
    backdrop: FerricBackdropState?,
    palette: FerricVisualPalette,
) {
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val animProgress = remember(entry) { Animatable(0f) }
    LaunchedEffect(entry) {
        animProgress.animateTo(1f, FerricSheetSpring)
    }
    val progress = animProgress.value.coerceIn(0f, 1.15f)
    val alphaAnim = progress.coerceIn(0f, 1f)
    val scaleAnim = 0.92f + 0.08f * progress

    val isAnchored = entry.placement is FerricPopupPlacement.Anchored
    val scrimMaxAlpha = when {
        isAnchored -> if (palette.isLiquidGlass) 0.04f else 0.14f
        palette.isLiquidGlass -> if (palette.isLight) 0.10f else 0.14f
        else -> 0.48f
    }
    val dismissInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    var cardRestOffset by remember(entry) { mutableStateOf(Offset.Zero) }
    var cardSize by remember(entry) { mutableStateOf(IntSize.Zero) }
    val shape = RoundedCornerShape(entry.cornerRadius)

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .blockUnderlyingTouches()
                .drawBehind {
                    drawRect(Color.Black.copy(alpha = scrimMaxAlpha * alphaAnim))
                }
                .clickable(
                    interactionSource = dismissInteraction,
                    indication = null,
                    onClick = { entry.onDismiss() },
                ),
        )

        val containerMod = when (val pl = entry.placement) {
            is FerricPopupPlacement.Centered -> Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .imePadding()
                .widthIn(max = 400.dp)
            is FerricPopupPlacement.Anchored -> {
                val screenW = with(density) { config.screenWidthDp.dp.toPx() }.roundToInt().coerceAtLeast(1)
                val screenH = with(density) { config.screenHeightDp.dp.toPx() }.roundToInt().coerceAtLeast(1)
                val marginPx = with(density) { 12.dp.toPx() }.roundToInt()
                val estW = if (cardSize.width > 0) cardSize.width else with(density) { 228.dp.toPx() }.roundToInt()
                val estH = if (cardSize.height > 0) cardSize.height else with(density) { 260.dp.toPx() }.roundToInt()
                val anchorRight = pl.anchorOffset.x.roundToInt() + pl.anchorSize.width
                val anchorBottom = pl.anchorOffset.y.roundToInt() + pl.anchorSize.height
                val rawX = anchorRight - estW
                val x = rawX.coerceIn(marginPx, (screenW - estW - marginPx).coerceAtLeast(marginPx))
                val belowFits = anchorBottom + estH + marginPx <= screenH
                val rawY = if (belowFits) anchorBottom + 6 else (pl.anchorOffset.y.roundToInt() - estH - 6)
                val minY = marginPx + with(density) { 32.dp.toPx() }.roundToInt()
                val y = rawY.coerceIn(minY, (screenH - estH - marginPx).coerceAtLeast(minY))
                Modifier
                    .offset { IntOffset(x, y) }
                    .widthIn(min = 204.dp, max = 256.dp)
            }
        }

        Box(
            modifier = containerMod
                .onGloballyPositioned { coords ->
                    cardRestOffset = coords.positionInRoot()
                    if (coords.size.width > 0 && coords.size.height > 0) {
                        cardSize = coords.size
                    }
                }
                .graphicsLayer {
                    alpha = alphaAnim
                    scaleX = scaleAnim
                    scaleY = scaleAnim
                }
                .clickable(
                    interactionSource = cardInteraction,
                    indication = null,
                    onClick = {},
                )
                .shadow(
                    elevation = if (palette.isLiquidGlass) 16.dp else 14.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.28f),
                    spotColor = Color.Black.copy(alpha = 0.36f),
                ),
        ) {
            if (palette.isLiquidGlass) {
                CompositionLocalProvider(LocalBackdropState provides backdrop) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .ferricLiquidGlass(
                                cornerRadius = entry.cornerRadius,
                                blurRadius = 2.6.dp,
                                refractionHeight = if (isAnchored) 20.dp else 22.dp,
                                refractionAmount = if (isAnchored) 18.dp else 20.dp,
                                chromaticDispersion = 0.75f,
                                saturation = 1.16f,
                                veilScale = 0.42f,
                                alwaysGlass = true,
                                tier = GlassTier.HERO_LENS,
                                screenOffsetProvider = { cardRestOffset },
                            ),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clip(shape)
                        .background(palette.elevated)
                        .border(1.dp, palette.border, shape),
                )
            }

            CompositionLocalProvider(LocalBackdropState provides null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape),
                    content = entry.content,
                )
            }
        }
    }
}

/**
 * In-window optical Liquid Glass dialog matching the Home Nav Pill's exact AGSL convex lens
 * refraction, blur, chromatic dispersion, and specular rim highlights.
 */
@Composable
fun FerricAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val host = LocalFerricDialogHost.current
    val palette = LocalFerricPalette.current
    if (host == null) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            modifier = ferricDialogGlassModifier(palette),
            containerColor = ferricDialogContainerColor(palette),
            tonalElevation = 0.dp,
            title = title,
            text = text,
            confirmButton = confirmButton,
            dismissButton = dismissButton,
        )
        return
    }

    val entry = remember {
        FerricDialogEntry(
            onDismiss = onDismissRequest,
            placement = FerricPopupPlacement.Centered,
            cornerRadius = if (palette.isLiquidGlass) 28.dp else palette.cornerRadiusDp.coerceIn(14.dp, 28.dp),
            content = {},
        )
    }
    SideEffect {
        entry.onDismiss = onDismissRequest
        entry.cornerRadius = if (palette.isLiquidGlass) 28.dp else palette.cornerRadiusDp.coerceIn(14.dp, 28.dp)
        entry.content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 20.dp),
            ) {
                if (title != null) {
                    ProvideTextStyle(
                        MaterialTheme.typography.headlineSmall.copy(
                            color = if (palette.isLiquidGlass && !palette.isLight) Color.White else palette.textPrimary,
                            fontWeight = FontWeight.Bold,
                        ),
                    ) {
                        CompositionLocalProvider(
                            LocalContentColor provides (if (palette.isLiquidGlass && !palette.isLight) Color.White else palette.textPrimary),
                        ) {
                            title()
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                if (text != null) {
                    ProvideTextStyle(
                        MaterialTheme.typography.bodyMedium.copy(
                            color = if (palette.isLiquidGlass && !palette.isLight) Color.White.copy(alpha = 0.86f) else palette.textSecondary,
                        ),
                    ) {
                        CompositionLocalProvider(
                            LocalContentColor provides (if (palette.isLiquidGlass && !palette.isLight) Color.White.copy(alpha = 0.86f) else palette.textSecondary),
                        ) {
                            text()
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (dismissButton != null) {
                        dismissButton()
                        Spacer(Modifier.width(8.dp))
                    }
                    confirmButton()
                }
            }
        }
    }
    DisposableEffect(host, entry) {
        host.add(entry)
        onDispose { host.remove(entry) }
    }
}

/**
 * In-window anchored Liquid Glass menu matching Home Pill AGSL lens distortion for Track 3-dot menus.
 */
@Composable
fun FerricLiquidMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    anchorOffset: Offset,
    anchorSize: IntSize,
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalFerricDialogHost.current
    val palette = LocalFerricPalette.current
    if (!expanded || host == null) return

    val entry = remember {
        FerricDialogEntry(
            onDismiss = onDismissRequest,
            placement = FerricPopupPlacement.Anchored(anchorOffset, anchorSize),
            cornerRadius = if (palette.isLiquidGlass) 20.dp else 16.dp,
            content = content,
        )
    }
    SideEffect {
        entry.onDismiss = onDismissRequest
        entry.placement = FerricPopupPlacement.Anchored(anchorOffset, anchorSize)
        entry.cornerRadius = if (palette.isLiquidGlass) 20.dp else 16.dp
        entry.content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                content = content,
            )
        }
    }
    DisposableEffect(host, entry) {
        host.add(entry)
        onDispose { host.remove(entry) }
    }
}
