package dev.livelydesk.ferric.ui.theme

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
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
) {
    var rootOffset: Offset = Offset.Zero
    internal var sourceCoords: LayoutCoordinates? = null
    var hasRecorded by mutableStateOf(false)
    internal var recordedFlag: Boolean = false
    var isRecordingSource: Boolean = false
    var contentSize: IntSize = IntSize.Zero
    var version: Long = 0L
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

    internal fun notifyObservers() {
        dispatchObservers()
        if (!postNotifyScheduled && observers.isNotEmpty()) {
            postNotifyScheduled = true
            mainHandler.post(postNotifyRunnable)
        }
    }
}

val LocalBackdropState = compositionLocalOf<FerricBackdropState?> { null }

@Composable
fun rememberFerricBackdropState(): FerricBackdropState {
    val rawLayer = rememberGraphicsLayer()
    return remember(rawLayer) { FerricBackdropState(rawLayer) }
}

private class FerricBackdropTargetNode(
    var backdrop: FerricBackdropState?,
) : Modifier.Node(), DrawModifierNode, FerricBackdropObserver {
    private var subscribedTo: FerricBackdropState? = null
    private var lastDrawnVersion: Long = -1L

    override fun onAttach() {
        syncSubscription()
    }

    override fun onDetach() {
        subscribedTo?.detachObserver(this)
        subscribedTo = null
        lastDrawnVersion = -1L
    }

    fun updateBackdrop(next: FerricBackdropState?) {
        if (backdrop === next) return
        backdrop = next
        if (isAttached) {
            syncSubscription()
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
    }

    override fun onBackdropUpdated() {
        val currentVersion = backdrop?.version ?: -1L
        if (isAttached && currentVersion != lastDrawnVersion) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        lastDrawnVersion = backdrop?.version ?: -1L
        drawContent()
    }
}

private class FerricBackdropTargetElement(
    private val backdrop: FerricBackdropState?,
) : ModifierNodeElement<FerricBackdropTargetNode>() {
    override fun create(): FerricBackdropTargetNode = FerricBackdropTargetNode(backdrop)

    override fun update(node: FerricBackdropTargetNode) {
        node.updateBackdrop(backdrop)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "ferricBackdropTarget"
    }

    override fun equals(other: Any?): Boolean =
        other is FerricBackdropTargetElement && backdrop === other.backdrop

    override fun hashCode(): Int = backdrop?.hashCode() ?: 0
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
            if (enabled && freezeCapture && backdrop.hasRecorded) {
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
                    backdrop.version++
                    if (!backdrop.recordedFlag) {
                        backdrop.recordedFlag = true
                        backdrop.hasRecorded = true
                    }
                } finally {
                    activeBackdropRecordDepth.set(recordDepth)
                    backdrop.isRecordingSource = false
                }
                drawLayer(backdrop.graphicsLayer)
                backdrop.notifyObservers()
            } else {
                drawContent()
            }
        }

// Full-surface convex optical Liquid Glass lens + symmetrical rim dispersion AGSL shader (API 33+).
private const val REFRACTION_DISPERSION_AGSL = """
uniform shader content;
uniform float2 bufferSize;
uniform float4 backdropBounds;
uniform float2 halfSize;
uniform float minHalf;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;
uniform float sharpDiagonals;
uniform float iosOptics;

float radiusAt(float2 coord, float4 radii) {
    if (coord.x >= 0.0) {
        if (coord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (coord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 safeSign(float2 v) {
    return float2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
}

float2 safeNormalize(float2 v) {
    float lenSq = dot(v, v);
    return lenSq > 1e-6 ? v * inversesqrt(lenSq) : float2(0.0);
}

// Smoothly preserves unit length near the rim while letting vectors vanish continuously across
// medial axes (y=0 on wide pills, x=0 on tall cards) instead of creating a step crease.
float2 softUnit(float2 v) {
    return v / max(length(v), 1.0);
}

float2 smoothAxisSign(float2 coord, float axisBand) {
    float2 t = clamp(coord / max(axisBand, 4.0), float2(-1.0), float2(1.0));
    float2 a = abs(t);
    return safeSign(coord) * (a * a * (3.0 - 2.0 * a));
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius, float useSharpDiagonals, float axisBand) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float2 s = useSharpDiagonals > 0.5 ? safeSign(coord) : smoothAxisSign(coord, axisBand);
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return s * safeNormalize(max(cornerCoord, 0.0) + float2(1e-4));
    } else if (useSharpDiagonals > 0.5) {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return s * float2(gradX, 1.0 - gradX);
    } else {
        // Smooth C1 transition across diagonal skeleton and medial axes prevents creases on
        // wide pills, toast banners, square cards, and sheets alike.
        float band = max(min(halfSize.x, halfSize.y) * 0.55, 28.0);
        float w = smoothstep(-band, band, cornerCoord.x - cornerCoord.y);
        return s * safeNormalize(float2(w, 1.0 - w) + float2(1e-4));
    }
}

// Smooth damped circle meniscus (preserves convex lens bend with finite rim slope at sd=0).
float smoothCircleMap(float x) {
    float c = clamp(x, 0.0, 1.0) * 0.945;
    float norm = 1.0 - sqrt(1.0 - 0.945 * 0.945);
    return (1.0 - sqrt(1.0 - c * c)) / max(norm, 1e-4);
}

half4 main(float2 coord) {
    float2 pillCoord = coord + offset;
    float2 centeredCoord = pillCoord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = min(sdRoundedRect(centeredCoord, halfSize, radius), 0.0);
    float distIn = -sd;

    float2 aspectCoord = centeredCoord / max(halfSize, float2(1.0));
    float ellipseR = clamp(length(aspectCoord), 0.0, 1.0);
    float u = clamp(distIn / max(minHalf, 1.0), 0.0, 1.0);
    float effRefractionH = max(min(refractionHeight, minHalf * 0.92), 1.0);
    float edgeT = clamp(1.0 - (distIn / effRefractionH), 0.0, 1.0);

    // Default panels/sheets blend smoothly into a radial dome; Share Cards opt into sharpDiagonals > 0.5
    // for crisp facet lens distortion; capsule pills (radius ~ minHalf) already have boxRatio = 0.
    float boxRatio = sharpDiagonals > 0.5
        ? 0.0
        : clamp((minHalf - radius) / max(minHalf * 0.35, 1.0), 0.0, 1.0);
    float s = mix(1.0 - u, ellipseR, boxRatio * (1.0 - edgeT));
    float fullSurfaceCurve = sin(s * 1.5707963);

    float rimCurve = smoothCircleMap(edgeT);
    float combinedCurve = iosOptics > 0.5
        ? mix(fullSurfaceCurve * 0.34, pow(rimCurve, 1.32), 0.80)
        : mix(fullSurfaceCurve, rimCurve, 0.30);

    // Symmetrical boundary normal with C1-continuous medial-axis vanishing (zero centerline crease).
    float gradRadius = min(radius * 1.25, minHalf);
    float axisBand = max(minHalf * 0.42, 8.0);
    float2 gradBase = gradSdRoundedRect(centeredCoord, halfSize, gradRadius, sharpDiagonals, axisBand);
    float2 radialDir = aspectCoord / max(length(aspectCoord), 0.25);
    float2 pillGrad = softUnit(gradBase + radialDir * (0.28 * (1.0 - 0.35 * u)));
    float2 boxGrad = softUnit(mix(gradBase, radialDir, clamp(0.88 * (1.0 - edgeT * 0.65), 0.0, 1.0)));
    float2 grad = depthEffect > 0.5
        ? softUnit(mix(pillGrad, boxGrad, boxRatio))
        : gradBase;

    // Inward convex barrel dome + full-surface lens bend: normalize dome amplitude against large
    // card heights so rectangular panels mirror capsule pill optics instead of folding edges inward.
    float2 domeNorm = iosOptics > 0.5
        ? float2(0.042, 0.042)
        : float2(
            0.068 * min(halfSize.x, 420.0) / max(halfSize.x, 1.0),
            0.24 * min(halfSize.y, 110.0) / max(halfSize.y, 1.0)
        );
    float2 barrelPull = centeredCoord * float2(
        domeNorm.x * (0.45 + 0.55 * u),
        domeNorm.y * (0.35 + 0.65 * u)
    );
    float2 lensShift = -(barrelPull + grad * (combinedCurve * refractionAmount));
    float2 safeMin = max(float2(0.5), backdropBounds.xy);
    float2 safeMax = min(max(bufferSize - float2(0.5), float2(1.0)), max(backdropBounds.zw, safeMin + float2(1.0)));
    float2 refractedCoord = clamp(coord + lensShift, safeMin, safeMax);

    half4 resultCol;
    if (chromaticAberration <= 0.001) {
        resultCol = content.eval(refractedCoord);
    } else {
        // Symmetrical prism dispersion flowing cleanly through the curved glass meniscus into corners
        float cornerBias = 0.36 + 0.64 * clamp(abs(aspectCoord.x) * abs(aspectCoord.y) * 1.35, 0.0, 1.0);
        float dispStrength = iosOptics > 0.5
            ? chromaticAberration * (0.14 * fullSurfaceCurve + 0.86 * pow(rimCurve, 1.25) * (0.55 + 0.45 * cornerBias))
            : chromaticAberration * (0.32 * fullSurfaceCurve + 0.68 * rimCurve * cornerBias);
        float maxDisp = iosOptics > 0.5 ? 9.5 : 5.2;
        float2 dispersedCoord = grad * min(dispStrength * (refractionAmount * 0.24 + 2.4), maxDisp);

        half4 refr = content.eval(refractedCoord);
        half4 refrRed = content.eval(clamp(refractedCoord + dispersedCoord, safeMin, safeMax));
        half4 refrBlue = content.eval(clamp(refractedCoord - dispersedCoord, safeMin, safeMax));
        resultCol = half4(refrRed.r, refr.g, refrBlue.b, refr.a);
    }

    if (iosOptics > 0.5) {
        // Apple iOS 26 Liquid Glass physical meniscus optics:
        // 1. Subtle recessed dark refractive inner trough just behind the outer lip (tactile 3D thickness)
        float trough = smoothstep(0.52, 0.82, edgeT) * (1.0 - smoothstep(0.84, 0.99, edgeT));
        resultCol.rgb *= (1.0 - trough * 0.13);

        // 2. Twin opposing Fresnel internal-reflection caustic arcs (upper-left catchlight + lower-right bounce)
        float fresnel = pow(rimCurve, 2.15);
        float ld = dot(grad, float2(-0.70710677, -0.70710677));
        float topArc = pow(max(ld, 0.0), 1.35);
        float botArc = pow(max(-ld, 0.0), 1.55);
        float caustic = fresnel * (0.28 * topArc + 0.20 * botArc + 0.06);

        // 3. Soft curved upper-lip liquid specular sheen (zero milky middle fog)
        float topLip = exp(-pow((aspectCoord.y + 0.86) * 4.4, 2.0)) * (1.0 - 0.30 * abs(aspectCoord.x)) * 0.15;
        resultCol.rgb = clamp(resultCol.rgb + half3(caustic + topLip), half3(0.0), half3(1.0));
    }

    return resultCol;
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
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return s * float2(gradX, 1.0 - gradX);
    }
}

half4 main(float2 coord) {
    float2 centered = coord - halfSize;
    float r = min(cornerRadius * 1.5, minHalf);
    float2 g = gradSdRoundedRect(centered, halfSize, r);
    float d = dot(g, lightDir);
    float intensity = pow(max(abs(d), 1e-4), falloff);
    float4 rim = d >= 0.0 ? topColor : bottomColor;
    float a = clamp(rim.a * (0.14 + intensity * 0.86), 0.0, 1.0);
    return half4(rim.rgb * a, a);
}
"""

private class GlassCache {
    var elementOffset by mutableStateOf(Offset.Zero)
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
    var lastRecordedVersion: Long = -1L
    var lastDx: Float = Float.NaN
    var lastDy: Float = Float.NaN
    var lastBMinX: Float = Float.NaN
    var lastBMinY: Float = Float.NaN
    var lastBMaxX: Float = Float.NaN
    var lastBMaxY: Float = Float.NaN
    var cachedEffect: androidx.compose.ui.graphics.RenderEffect? = null
    var refractionShader: Any? = null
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
    ): androidx.compose.ui.graphics.RenderEffect {
        val satMatrix = ColorMatrix().apply {
            setSaturation(saturation.coerceIn(1.0f, 2.2f))
        }
        val satEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(satMatrix))
        val clampedBlur = blurPx.coerceIn(1f, 64f)
        val blurEffect = RenderEffect.createBlurEffect(
            clampedBlur,
            clampedBlur,
            satEffect,
            Shader.TileMode.CLAMP,
        )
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
        )
    }

    fun isCrossWindowBlurEnabled(context: android.content.Context): Boolean = runCatching {
        context.getSystemService(android.view.WindowManager::class.java)?.isCrossWindowBlurEnabled == true
    }.getOrDefault(false)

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
    fun chainRefraction(
        cache: GlassCache,
        baseBlur: RenderEffect,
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
        shader.setFloatUniform("refractionHeight", refractionHeightPx.coerceIn(4f, minHalf))
        shader.setFloatUniform("refractionAmount", refractionAmountPx.coerceAtLeast(0f))
        shader.setFloatUniform("depthEffect", 1.0f)
        shader.setFloatUniform("chromaticAberration", dispersion.coerceIn(0f, 1.50f))
        shader.setFloatUniform("sharpDiagonals", if (sharpDiagonals) 1.0f else 0.0f)
        shader.setFloatUniform("iosOptics", if (iosOptics) 1.0f else 0.0f)
        val lensEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
        RenderEffect.createChainEffect(lensEffect, baseBlur).asComposeRenderEffect()
    }.getOrElse {
        baseBlur.asComposeRenderEffect()
    }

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
        shader.setFloatUniform("halfSize", halfW, halfH)
        shader.setFloatUniform("minHalf", minHalf)
        shader.setFloatUniform("cornerRadius", radiusPx.coerceAtMost(minHalf))
        shader.setFloatUniform("lightDir", -0.70710677f, -0.70710677f)
        shader.setFloatUniform("falloff", if (iosOptics) 1.35f else 1.0f)
        if (iosOptics) {
            shader.setFloatUniform("topColor", 1.0f, 1.0f, 1.0f, 0.92f)
            shader.setFloatUniform("bottomColor", 0.88f, 0.95f, 1.0f, 0.68f)
        } else if (isLight) {
            shader.setFloatUniform("topColor", 1.0f, 1.0f, 1.0f, 0.90f)
            shader.setFloatUniform("bottomColor", 0.06f, 0.07f, 0.09f, 0.16f)
        } else {
            shader.setFloatUniform("topColor", 1.0f, 1.0f, 1.0f, 0.62f)
            shader.setFloatUniform("bottomColor", 0.90f, 0.94f, 1.0f, 0.34f)
        }
        ShaderBrush(shader).also { cache.cachedRimBrush = it }
    }.getOrNull()

    fun prewarm() {
        runCatching {
            RuntimeShader(REFRACTION_DISPERSION_AGSL).apply {
                setFloatUniform("bufferSize", 256f, 128f)
                setFloatUniform("backdropBounds", 1f, 1f, 255f, 127f)
                setFloatUniform("halfSize", 100f, 40f)
                setFloatUniform("minHalf", 40f)
                setFloatUniform("offset", -24f, -24f)
                setFloatUniform("cornerRadii", 40f, 40f, 40f, 40f)
                setFloatUniform("refractionHeight", 24f)
                setFloatUniform("refractionAmount", 24f)
                setFloatUniform("depthEffect", 1f)
                setFloatUniform("chromaticAberration", 0.85f)
                setFloatUniform("sharpDiagonals", 0f)
                setFloatUniform("iosOptics", 0f)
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
    blurRadius: Dp = 7.5.dp,
    refractionHeight: Dp = 22.dp,
    refractionAmount: Dp = 22.dp,
    chromaticDispersion: Float = 0.85f,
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

    val isHero = tier == GlassTier.HERO_LENS
    val glassLayer = if (isHero && backdrop != null) rememberGraphicsLayer() else null
    val cache = remember { GlassCache() }
    val shape = shapeOverride ?: RoundedCornerShape(cornerRadius)
    val opacityNorm = palette.glassOpacity.coerceIn(0.20f, 0.95f)
    // Gentle linear range across 20%..95% frost slider so turning opacity up stays airy crystal
    // glass instead of turning into heavy near-opaque black.
    val opacityUserScale = (0.72f + (opacityNorm - 0.50f) * 0.45f).coerceIn(0.58f, 1.05f)

    // Luminous crystal veil: keep underlying vivid colors bright and legible
    // without drowning the glass in black soot.
    val baseVeilAlpha = if (palette.isLight) 0.54f else 0.56f
    val heroVeilAlpha = when {
        anchorAlphaOverride != null -> anchorAlphaOverride.coerceIn(0f, 0.85f)
        tintAlpha != null -> tintAlpha.coerceIn(0.05f, 0.85f)
        else -> (baseVeilAlpha * veilScale.coerceIn(0.25f, 1.15f) * opacityUserScale)
            .coerceIn(0.14f, if (palette.isLight) 0.66f else 0.48f)
    }
    val horizonDarkBase = lerp(Color(0xFF101216), palette.glassTint, 0.22f)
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
                0.0f to Color.White.copy(alpha = if (palette.isLight) 0.40f else if (isHero) 0.22f else 0.13f),
                0.28f to lerp(Color.White, accentGlow, 0.52f).copy(alpha = if (isHero) 0.09f else 0.06f),
                0.66f to Color.White.copy(alpha = if (palette.isLight) 0.04f else if (isHero) 0.04f else 0.0f),
                1.0f to Color.White.copy(alpha = if (palette.isLight) 0.14f else if (isHero) 0.10f else 0.05f),
            )
        } else {
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = if (palette.isLight) 0.36f else if (isHero) 0.20f else 0.11f),
                0.26f to Color.White.copy(alpha = if (palette.isLight) 0.08f else if (isHero) 0.07f else 0.02f),
                0.66f to Color.White.copy(alpha = if (palette.isLight) 0.02f else if (isHero) 0.04f else 0.0f),
                1.0f to Color.White.copy(alpha = if (palette.isLight) 0.16f else if (isHero) 0.09f else 0.04f),
            )
        }
    }
    val rimStrokeBrush = remember(palette.isLight, accentGlow) {
        Brush.linearGradient(
            colors = if (palette.isLight) {
                listOf(
                    Color.White.copy(alpha = 0.90f),
                    Color.White.copy(alpha = 0.32f),
                    Color(0xFF1F222A).copy(alpha = 0.16f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.56f),
                    Color.White.copy(alpha = 0.12f),
                    (if (accentGlow != Color.Unspecified) accentGlow else Color.White).copy(alpha = 0.34f),
                )
            },
        )
    }

    this
        .then(
            if (isHero && backdrop != null) {
                FerricBackdropTargetElement(backdrop)
            } else {
                Modifier
            },
        )
        .then(
            if (screenOffsetProvider == null) {
                Modifier.onGloballyPositioned { coords ->
                    cache.lastCoords = coords
                    cache.elementOffset = coords.positionInRoot()
                }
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
            val blurScale = if (iosGlassOptics) 1.0f else (0.70f + opacityNorm * 0.40f).coerceIn(0.60f, 1.25f)
            val blurPx = (blurRadius.toPx() * blurScale).coerceIn(if (iosGlassOptics) 1.5f else 4f, 56f)
            val halfMinPx = min(w, h) * 0.5f
            val refHeightPx = refractionHeight.toPx().coerceAtMost(halfMinPx * 0.85f)
            val refAmountPx = refractionAmount.toPx().coerceAtMost(halfMinPx * 0.78f)
            val rimStrokePx = (if (iosGlassOptics) 1.45.dp else if (isHero) 1.05.dp else 0.85.dp).toPx()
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

            val rimGeometryDirty = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (
                cache.cachedRimBrush == null ||
                    cache.lastRimSize != intSize ||
                    cache.lastRimRadiusPx != radiusPx ||
                    cache.lastRimLightMode != palette.isLight
                )
            if (rimGeometryDirty && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
            val canLiveRefract = isHero &&
                glassLayer != null &&
                activeBackdrop != null &&
                !activeBackdrop.isRecordingSource &&
                activeBackdrop.hasRecorded &&
                activeBackdrop.contentSize.width >= 4 &&
                activeBackdrop.contentSize.height >= 4 &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

            if (canLiveRefract) {
                // Read transformKey inside draw scope so parent scale/rotation/3D-tilt slider drags
                // immediately re-record the exact inverse-projected backdrop into glassLayer.
                val observedTransformHash = transformKey?.hashCode() ?: 0
                if (observedTransformHash == Int.MIN_VALUE && w < 0f) {
                    drawContent()
                    return@drawWithContent
                }
                val elementPos = screenOffsetProvider?.invoke() ?: cache.elementOffset
                val dx = elementPos.x - activeBackdrop.rootOffset.x
                val dy = elementPos.y - activeBackdrop.rootOffset.y
                val padPx = ceil(max(blurPx * 1.4f, refAmountPx * 1.35f).toDouble()).toInt().coerceIn(12, 96)
                val padF = padPx.toFloat()
                val paddedW = (intSize.width + 2 * padPx).coerceAtLeast(1)
                val paddedH = (intSize.height + 2 * padPx).coerceAtLeast(1)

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

                val effectDirty = cache.cachedEffect == null ||
                    cache.lastSize != intSize ||
                    cache.lastPadPx != padPx ||
                    abs(cache.lastBMinX - bMinX) > 0.5f ||
                    abs(cache.lastBMinY - bMinY) > 0.5f ||
                    abs(cache.lastBMaxX - bMaxX) > 0.5f ||
                    abs(cache.lastBMaxY - bMaxY) > 0.5f ||
                    abs(cache.lastRadiusPx - radiusPx) > 0.25f ||
                    abs(cache.lastTlRadiusPx - tlR) > 0.25f ||
                    abs(cache.lastTrRadiusPx - trR) > 0.25f ||
                    abs(cache.lastBrRadiusPx - brR) > 0.25f ||
                    abs(cache.lastBlRadiusPx - blR) > 0.25f ||
                    abs(cache.lastBlurPx - blurPx) > 0.35f ||
                    abs(cache.lastSaturation - saturation) > 0.02f ||
                    abs(cache.lastRefractionHeightPx - refHeightPx) > 0.25f ||
                    abs(cache.lastRefractionAmountPx - refAmountPx) > 0.25f ||
                    abs(cache.lastDispersion - chromaticDispersion) > 0.02f ||
                    cache.lastSharpDiagonals != sharpDiagonals ||
                    cache.lastIosOptics != iosGlassOptics ||
                    cache.lastLightMode != palette.isLight

                if (effectDirty) {
                    cache.lastSize = intSize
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
                    cache.lastDispersion = chromaticDispersion
                    cache.lastSharpDiagonals = sharpDiagonals
                    cache.lastIosOptics = iosGlassOptics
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
                        dispersion = chromaticDispersion,
                        sharpDiagonals = sharpDiagonals,
                        iosOptics = iosGlassOptics,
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
                            drawLayer(activeBackdrop.graphicsLayer)
                            drawContext.canvas.restore()
                        } else {
                            translate(left = padF - dx, top = padF - dy) {
                                drawLayer(activeBackdrop.graphicsLayer)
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
            val rimBrush = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cache.cachedRimBrush ?: rimStrokeBrush
            } else {
                rimStrokeBrush
            }
            val rimBlend = if (!palette.isLight && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
                                    blurRadius = 7.5.dp,
                                    refractionHeight = 24.dp,
                                    refractionAmount = 22.dp,
                                    chromaticDispersion = 0.85f,
                                    saturation = 1.56f,
                                    veilScale = 0.28f,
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
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    isDragging = true
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    var lastEmitted = computeForX(down.position.x)
                    currentOnChange(lastEmitted)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed || event.changes.none { it.pressed }) {
                                currentOnFinished?.invoke()
                                break
                            }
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
                val y = rawY.coerceIn(marginPx + with(density) { 32.dp.toPx() }.roundToInt(), (screenH - estH - marginPx).coerceAtLeast(marginPx))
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
                                blurRadius = 7.5.dp,
                                refractionHeight = if (isAnchored) 22.dp else 24.dp,
                                refractionAmount = if (isAnchored) 20.dp else 22.dp,
                                chromaticDispersion = 0.85f,
                                saturation = 1.56f,
                                veilScale = 0.28f,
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
