package dev.livelydesk.ferric.ui.screens

import android.app.Activity
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.livelydesk.ferric.ui.components.ArtworkThumb
import dev.livelydesk.ferric.ui.theme.blockUnderlyingTouches
import dev.livelydesk.ferric.ui.theme.rememberDisplayHeavyFont
import dev.livelydesk.ferric.ui.theme.resolveUiFontFamily
import dev.livelydesk.ferric.util.RecapPosterRenderer
import dev.livelydesk.ferric.util.RecapPosterTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.ferric_mobile_ffi.FfiAnnualRecap
import uniffi.ferric_mobile_ffi.FfiRecapEra
import uniffi.ferric_mobile_ffi.FfiRecapTrackStat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

private val MONTH_NAMES = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private val MONTH_FULL = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)

// Harmonious, refined luminous bar tones for the 5-artist evolution race (zero rainbow clutter)
private val RACE_TONES = listOf(
    Color(0xFFF8FAFC),
    Color(0xFF38BDF8),
    Color(0xFF818CF8),
    Color(0xFFFB7185),
    Color(0xFFFBBF24),
)

private val ExpoEaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private const val TOTAL_SLIDES = 10
private const val STORY_SLIDE_MS = 8800L

/**
 * Cohesive dark cinema atmospheres for all 10 chapters.
 * Every chapter preserves OLED-grade dark luminance with rich chromatic aurora depth
 * (zero blinding white/neon flashbangs, >12:1 headline legibility on every frame).
 */
private data class RecapMood(
    val base: Color,
    val silkA: Color,
    val silkB: Color,
    val silkC: Color,
    val accent: Color,
    val secondary: Color,
)

private val RECAP_MOODS = listOf(
    // 0: Overture — Obsidian Indigo + Warm Amber
    RecapMood(Color(0xFF07080F), Color(0xFF4F46E5), Color(0xFF1E3A8A), Color(0xFFD97706), Color(0xFFFBBF24), Color(0xFF818CF8)),
    // 1: #1 Anthem — Smoked Burgundy + Champagne Rose
    RecapMood(Color(0xFF10070B), Color(0xFFBE123C), Color(0xFF4C0519), Color(0xFFD97706), Color(0xFFFB7185), Color(0xFFFDE68A)),
    // 2: Top 5 Songs — Deep Sapphire + Ice Cyan
    RecapMood(Color(0xFF060C1A), Color(0xFF0284C7), Color(0xFF1E1B4B), Color(0xFF6366F1), Color(0xFF38BDF8), Color(0xFFA5B4FC)),
    // 3: Top Artists — Abyssal Emerald + Luminous Mint
    RecapMood(Color(0xFF050F0D), Color(0xFF059669), Color(0xFF064E3B), Color(0xFF0D9488), Color(0xFF34D399), Color(0xFFA7F3D0)),
    // 4: 12-Month Artist Race — Deep Slate Carbon + Sky Blue
    RecapMood(Color(0xFF080A11), Color(0xFF2563EB), Color(0xFF1E293B), Color(0xFF7C3AED), Color(0xFF38BDF8), Color(0xFFC4B5FD)),
    // 5: Top Albums — Velvet Espresso + Warm Copper
    RecapMood(Color(0xFF110A07), Color(0xFFC2410C), Color(0xFF451A03), Color(0xFFD97706), Color(0xFFFB923C), Color(0xFFFDE68A)),
    // 6: 24-Hour Sonic Rhythm — Midnight Ultramarine + Dawn Gold
    RecapMood(Color(0xFF060918), Color(0xFF1D4ED8), Color(0xFF0F172A), Color(0xFF0D9488), Color(0xFFFBBF24), Color(0xFF2DD4BF)),
    // 7: Your Year in Chapters — Smoked Plum + Soft Coral
    RecapMood(Color(0xFF0F0714), Color(0xFF9333EA), Color(0xFF3B0764), Color(0xFFE11D48), Color(0xFFFB7185), Color(0xFFD8B4FE)),
    // 8: Taste Profile & Streaks — Deep Petrol + Electric Aqua
    RecapMood(Color(0xFF050E14), Color(0xFF0891B2), Color(0xFF0C4A6E), Color(0xFFD97706), Color(0xFF22D3EE), Color(0xFFFBBF24)),
    // 9: Share Poster Studio — Obsidian Gold + Warm Ember
    RecapMood(Color(0xFF09080E), Color(0xFFB45309), Color(0xFF1E1B4B), Color(0xFFEA580C), Color(0xFFFBBF24), Color(0xFFFB923C)),
)

private val INK_PRIMARY = Color(0xFFF8FAFC)
private val INK_SECONDARY = Color(0xFFB8C0D4)
private val INK_TERTIARY = Color(0xFF7D869E)
private val GLASS_FILL = Color(0x14FFFFFF)
private val GLASS_FILL_STRONG = Color(0x20FFFFFF)
private val GLASS_RIM = Color(0x24FFFFFF)

// Cinema-grade domain-warped liquid silk aurora shader (API 33+ AGSL) with fine organic film grain
private const val RECAP_LIQUID_SILK_AGSL = """
uniform float2 uRes;
uniform float uTime;
uniform float uAudio;
uniform float uSlide;
uniform float3 uBase;
uniform float3 uSilkA;
uniform float3 uSilkB;
uniform float3 uSilkC;

float hash21(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(uRes, float2(1.0));
    float aspect = uRes.x / max(uRes.y, 1.0);
    float t = uTime * 0.28;
    float s = uSlide * 0.85;

    // Two-stage smooth liquid domain warp (silk cloth fold dynamics)
    float2 p = (uv - 0.5) * float2(aspect, 1.0);
    float2 q = float2(
        sin(p.y * 2.6 + t * 1.15 + s) * 0.24 + cos(p.x * 2.1 - t * 0.85) * 0.16,
        cos(p.x * 2.5 - t * 0.95 + s) * 0.24 + sin(p.y * 2.2 + t * 0.78) * 0.16
    );
    float2 r = float2(
        sin((p.y + q.y) * 3.1 - t * 0.72) * 0.14,
        cos((p.x + q.x) * 2.9 + t * 0.64) * 0.14
    );
    float2 w = p + q + r;

    // Three floating atmospheric light fields
    float2 c0 = float2(0.32 * aspect + sin(t * 0.7 + s) * 0.18, -0.26 + cos(t * 0.55) * 0.14);
    float2 c1 = float2(-0.30 * aspect + cos(t * 0.62 - s) * 0.18, 0.24 + sin(t * 0.68) * 0.15);
    float2 c2 = float2(0.05 + sin(t * 0.48 + 1.4) * 0.22, 0.04 + cos(t * 0.52) * 0.18);

    float d0 = length(w - c0);
    float d1 = length(w - c1);
    float d2 = length(w - c2);

    float w0 = exp(-d0 * d0 * (2.2 - uAudio * 0.35));
    float w1 = exp(-d1 * d1 * 2.4);
    float w2 = exp(-d2 * d2 * 3.0);

    // Sculpted liquid silk fold highlight (subtle anisotropic satin sheen)
    float fold = sin(w.x * 4.2 + w.y * 3.1 - t * 1.35);
    float caustic = pow(clamp(0.5 + 0.5 * fold, 0.0, 1.0), 5.0) * (0.11 + uAudio * 0.08);

    float3 col = uBase;
    col += uSilkA * (w0 * (0.46 + uAudio * 0.16));
    col += uSilkB * (w1 * 0.42);
    col += uSilkC * (w2 * (0.28 + uAudio * 0.10));
    col += mix(uSilkA, uSilkC, uv.y) * caustic * smoothstep(1.15, 0.15, length(p));

    // Gentle theater vignette so foreground typography always floats effortlessly
    float vig = clamp(1.0 - dot(p, p) * 0.42, 0.52, 1.0);
    col *= vig;

    // Fine cinema film grain (eliminates 8-bit banding and gives tactile depth)
    float grain = (hash21(floor(fragCoord) + fract(uTime * 0.07)) - 0.5) * 0.022;
    col = clamp(col + grain, 0.0, 1.0);

    return half4(half3(col), 1.0h);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object RecapSilkApi33Bridge {
    @androidx.annotation.DoNotInline
    fun createShaderAndBrush(): Pair<Any, ShaderBrush>? = runCatching {
        val shader = android.graphics.RuntimeShader(RECAP_LIQUID_SILK_AGSL)
        shader as Any to ShaderBrush(shader)
    }.getOrNull()

    @androidx.annotation.DoNotInline
    fun updateUniforms(
        shaderObj: Any,
        width: Float,
        height: Float,
        time: Float,
        audio: Float,
        slide: Float,
        base: Color,
        silkA: Color,
        silkB: Color,
        silkC: Color,
    ) {
        val shader = shaderObj as? android.graphics.RuntimeShader ?: return
        shader.setFloatUniform("uRes", width, height)
        shader.setFloatUniform("uTime", time)
        shader.setFloatUniform("uAudio", audio)
        shader.setFloatUniform("uSlide", slide)
        shader.setFloatUniform("uBase", base.red, base.green, base.blue)
        shader.setFloatUniform("uSilkA", silkA.red, silkA.green, silkA.blue)
        shader.setFloatUniform("uSilkB", silkB.red, silkB.green, silkB.blue)
        shader.setFloatUniform("uSilkC", silkC.red, silkC.green, silkC.blue)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecapSheet(
    recap: FfiAnnualRecap?,
    selectedYear: Int,
    isAudioPlaying: Boolean = false,
    audioEnergyProvider: () -> Float = { 0f },
    onSelectYear: (Int) -> Unit,
    onSaveTopPlaylist: (Int) -> Unit,
    onPlayTrack: (FfiRecapTrackStat) -> Unit,
    onPlayEra: (FfiRecapEra) -> Unit = {},
    onSyncHistory: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    // Force crisp white status bar & navigation bar icons while dark Recap stage is visible
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val prevLightStatus = controller?.isAppearanceLightStatusBars
        val prevLightNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            if (prevLightStatus != null) controller.isAppearanceLightStatusBars = prevLightStatus
            if (prevLightNav != null) controller.isAppearanceLightNavigationBars = prevLightNav
        }
    }

    val displayFont = rememberDisplayHeavyFont(weight = 850)
    val bodyFont = remember { resolveUiFontFamily("dm sans") }
    val monoFont = remember { resolveUiFontFamily("jetbrains mono") }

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

    val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val pagerState = rememberPagerState(pageCount = { TOTAL_SLIDES })
    var quizPickedTrackId by remember(selectedYear) { mutableStateOf<String?>(null) }
    var storyPaused by remember { mutableStateOf(false) }
    var holdPaused by remember { mutableStateOf(false) }
    var selectedPosterTheme by remember { mutableStateOf(RecapPosterTheme.OBSIDIAN) }

    LaunchedEffect(selectedYear) {
        onSelectYear(selectedYear)
    }

    val page = pagerState.currentPage.coerceIn(0, RECAP_MOODS.lastIndex)
    val mood = RECAP_MOODS[page]
    val animBase by animateColorAsState(mood.base, tween(620, easing = ExpoEaseOut), label = "silk_base")
    val animSilkA by animateColorAsState(mood.silkA, tween(680, easing = ExpoEaseOut), label = "silk_a")
    val animSilkB by animateColorAsState(mood.silkB, tween(680, easing = ExpoEaseOut), label = "silk_b")
    val animSilkC by animateColorAsState(mood.silkC, tween(680, easing = ExpoEaseOut), label = "silk_c")
    val animAccent by animateColorAsState(mood.accent, tween(520, easing = ExpoEaseOut), label = "silk_accent")
    val animSlideFloat by animateFloatAsState(page.toFloat(), tween(680, easing = ExpoEaseOut), label = "silk_slide")

    val hasData = recap != null && recap.totalPlays.toLong() > 0L

    // Ambient real artwork URL for subtle atmospheric wash behind the silk shader
    val ambientArtUrl = remember(recap, page) {
        if (recap == null) null
        else when (page) {
            0, 1, 2, 9 -> recap.topTracks.firstOrNull()?.thumbnailUrl
            3, 4 -> recap.topArtists.firstOrNull()?.thumbnailUrl
                ?: recap.topTracks.firstOrNull()?.thumbnailUrl
            5 -> recap.topAlbums.firstOrNull()?.thumbnailUrl
                ?: recap.topTracks.firstOrNull()?.thumbnailUrl
            7 -> recap.eras.firstOrNull()?.thumbnailUrl
                ?: recap.topTracks.firstOrNull()?.thumbnailUrl
            else -> recap.topTracks.firstOrNull()?.thumbnailUrl
        }
    }

    val autoAdvanceBlocked = !hasData ||
        !isResumed ||
        storyPaused ||
        holdPaused ||
        pagerState.isScrollInProgress ||
        (page == 1 && quizPickedTrackId == null && recap.topTracks.isNotEmpty()) ||
        page == 4 ||
        page == 6 ||
        page >= TOTAL_SLIDES - 1

    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockUnderlyingTouches()
            .background(animBase)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    holdPaused = true
                    waitForUpOrCancellation()
                    holdPaused = false
                }
            },
    ) {
        // Layer 0: Cinema-grade AGSL Liquid Silk Aurora Shader (zero cheap geometric clip-art!)
        RecapLiquidSilkBackdrop(
            isResumed = isResumed,
            slideFloat = animSlideFloat,
            base = animBase,
            silkA = animSilkA,
            silkB = animSilkB,
            silkC = animSilkC,
            audioEnergyProvider = audioEnergyProvider,
            modifier = Modifier.fillMaxSize(),
        )

        // Layer 0b: Subtle blurred hero album-art atmosphere wash (Apple Music Replay depth)
        if (!ambientArtUrl.isNullOrBlank()) {
            ArtworkThumb(
                url = ambientArtUrl,
                size = 520.dp,
                decodeMaxPx = 192,
                cornerRadius = 0.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.16f; scaleX = 1.24f; scaleY = 1.24f }
                    .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(48.dp) else Modifier),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to animBase.copy(alpha = 0.42f),
                            0.55f to animBase.copy(alpha = 0.28f),
                            1.0f to animBase.copy(alpha = 0.72f),
                        ),
                    ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Segmented Story Progress Track (isolated leaf so ticks never recompose pager)
            RecapStoryTrack(
                selectedYear = selectedYear,
                page = page,
                hasData = hasData,
                autoAdvanceBlocked = autoAdvanceBlocked,
                accentColor = animAccent,
                onSelectPage = { idx ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch { pagerState.animateScrollToPage(idx) }
                },
                onAdvanceNext = {
                    if (page < TOTAL_SLIDES - 1) {
                        scope.launch { pagerState.animateScrollToPage(page + 1) }
                    }
                },
            )

            // Clean, Uncluttered Studio Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onSelectYear((selectedYear - 1).coerceAtLeast(2020)) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous year", tint = INK_PRIMARY)
                    }
                    Text(
                        text = "$selectedYear",
                        fontFamily = displayFont,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = INK_PRIMARY,
                        letterSpacing = 0.4.sp,
                    )
                    if (selectedYear < currentYear) {
                        IconButton(
                            onClick = { onSelectYear((selectedYear + 1).coerceAtMost(currentYear)) },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Rounded.ChevronRight, contentDescription = "Next year", tint = INK_PRIMARY)
                        }
                    } else {
                        Spacer(Modifier.width(8.dp))
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (hasData && recap.topTracks.isNotEmpty()) {
                        val topTrack = recap.topTracks.first()
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (isAudioPlaying) animAccent.copy(alpha = 0.22f) else GLASS_FILL)
                                .border(
                                    0.8.dp,
                                    if (isAudioPlaying) animAccent.copy(alpha = 0.55f) else GLASS_RIM,
                                    RoundedCornerShape(999.dp),
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPlayTrack(topTrack)
                                    onToast("Playing ${topTrack.title}")
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (isAudioPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
                                contentDescription = "Play #1 soundtrack",
                                tint = if (isAudioPlaying) animAccent else INK_PRIMARY,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (isAudioPlaying) "Playing" else "Play #1",
                                fontFamily = bodyFont,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = INK_PRIMARY,
                            )
                        }
                    }
                    if (hasData) {
                        IconButton(
                            onClick = { storyPaused = !storyPaused },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = if (storyPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = if (storyPaused) "Resume story" else "Pause story",
                                tint = INK_PRIMARY,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close recap", tint = INK_PRIMARY)
                    }
                }
            }

            if (!hasData) {
                EmptyRecapStage(
                    year = selectedYear,
                    accent = animAccent,
                    displayFont = displayFont,
                    bodyFont = bodyFont,
                    onSyncHistory = onSyncHistory,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { p ->
                        val pMood = RECAP_MOODS[p.coerceIn(0, RECAP_MOODS.lastIndex)]
                        val isCurrent = p == pagerState.currentPage
                        val pageOffset = ((pagerState.currentPage - p) + pagerState.currentPageOffsetFraction)
                            .coerceIn(-1f, 1f)

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val absOff = abs(pageOffset)
                                    val sc = 1f - absOff * 0.045f
                                    scaleX = sc
                                    scaleY = sc
                                    alpha = (1f - absOff * 0.42f).coerceIn(0.35f, 1f)
                                }
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            when (p) {
                                0 -> OvertureMinutesSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                )
                                1 -> TopSongSpotlightSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    pickedTrackId = quizPickedTrackId,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                    onPick = { pickedId ->
                                        quizPickedTrackId = pickedId
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onPlayTop = { top ->
                                        onPlayTrack(top)
                                        onToast("Playing ${top.title}")
                                    },
                                )
                                2 -> TopSongsSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                    onPlayTrack = { track ->
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onPlayTrack(track)
                                        onToast("Playing ${track.title}")
                                    },
                                    onSavePlaylist = { onSaveTopPlaylist(recap.year) },
                                )
                                3 -> TopArtistsSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                )
                                4 -> ArtistEvolutionRaceSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                )
                                5 -> TopAlbumsGallerySlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                )
                                6 -> ListeningRhythmSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                )
                                7 -> SoundErasSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                    onPlayEra = { era ->
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onPlayEra(era)
                                        onToast("Playing ${era.topTrackTitle.ifBlank { era.topArtist }}")
                                    },
                                )
                                8 -> TasteProfileAndStreaksSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                )
                                else -> SharePosterFinaleSlide(
                                    recap = recap,
                                    mood = pMood,
                                    active = isCurrent,
                                    selectedTheme = selectedPosterTheme,
                                    displayFont = displayFont,
                                    bodyFont = bodyFont,
                                    monoFont = monoFont,
                                    onSelectTheme = {
                                        selectedPosterTheme = it
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    onSyncHistory = onSyncHistory,
                                    onSavePlaylist = { onSaveTopPlaylist(recap.year) },
                                    onSharePoster = {
                                        scope.launch {
                                            RecapPosterRenderer.shareRecapPoster(context, recap, selectedPosterTheme)
                                                .onFailure { err -> onToast("Share failed: ${err.message}") }
                                        }
                                    },
                                )
                            }
                        }
                    }

                    // Thin edge navigation taps (20dp) so center content remains 100% interactive
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(20.dp)
                            .fillMaxHeight()
                            .clickable(
                                enabled = page > 0,
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch { pagerState.animateScrollToPage((page - 1).coerceAtLeast(0)) }
                                },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(20.dp)
                            .fillMaxHeight()
                            .clickable(
                                enabled = page < TOTAL_SLIDES - 1,
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch { pagerState.animateScrollToPage((page + 1).coerceAtMost(TOTAL_SLIDES - 1)) }
                                },
                            ),
                    )
                }
            }

            // Cohesive Luxury Footer Bar (no ghost disabled Back button, no jarring color flashes)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (page > 0) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(GLASS_FILL)
                            .border(0.8.dp, GLASS_RIM, RoundedCornerShape(999.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch { pagerState.animateScrollToPage((page - 1).coerceAtLeast(0)) }
                            }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "Back",
                            fontFamily = bodyFont,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = INK_PRIMARY,
                        )
                    }
                } else {
                    Spacer(Modifier.width(74.dp))
                }

                Text(
                    text = String.format(Locale.US, "%02d / %02d", page + 1, TOTAL_SLIDES),
                    fontFamily = monoFont,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = INK_TERTIARY,
                    letterSpacing = 1.sp,
                )

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(INK_PRIMARY)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (page >= TOTAL_SLIDES - 1) {
                                onDismiss()
                            } else {
                                scope.launch { pagerState.animateScrollToPage(page + 1) }
                            }
                        }
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = if (page >= TOTAL_SLIDES - 1) "Done" else "Next",
                        fontFamily = displayFont,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFF090A0F),
                    )
                }
            }
        }
    }
}

@Composable
private fun RecapLiquidSilkBackdrop(
    isResumed: Boolean,
    slideFloat: Float,
    base: Color,
    silkA: Color,
    silkB: Color,
    silkC: Color,
    audioEnergyProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val frameTick = remember { mutableLongStateOf(0L) }
    val state = remember { floatArrayOf(0f, 0f) } // [0]=elapsed, [1]=smoothed audio
    val agslHolder = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            RecapSilkApi33Bridge.createShaderAndBrush()
        } else {
            null
        }
    }

    LaunchedEffect(isResumed) {
        if (!isResumed) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last == 0L) {
                    last = now
                    return@withFrameNanos
                }
                val dtNanos = now - last
                // Pace ambient silk AGSL passes cleanly (~48fps instead of 120Hz full-screen burn)
                if (dtNanos < 20_000_000L) {
                    return@withFrameNanos
                }
                val dt = (dtNanos.coerceIn(1_000_000L, 64_000_000L)) / 1_000_000_000f
                last = now
                state[0] = (state[0] + dt) % 6283f
                val rawAudio = audioEnergyProvider().coerceIn(0f, 1f)
                val breath = (0.5f + 0.5f * sin(state[0] * 1.9f)) * 0.22f
                val target = if (rawAudio > 0.04f) rawAudio else breath
                state[1] += (target - state[1]) * (dt * 7.5f).coerceAtMost(1f)
                frameTick.longValue++
            }
        }
    }

    // Cached origin-centered radial gradients for API 28-32 fallback (zero per-frame allocs)
    val fallbackBrushes = remember(silkA, silkB, silkC) {
        Triple(
            Brush.radialGradient(listOf(silkA.copy(alpha = 0.44f), Color.Transparent), Offset.Zero, 680f),
            Brush.radialGradient(listOf(silkB.copy(alpha = 0.40f), Color.Transparent), Offset.Zero, 660f),
            Brush.radialGradient(listOf(silkC.copy(alpha = 0.28f), Color.Transparent), Offset.Zero, 560f),
        )
    }

    Canvas(modifier = modifier) {
        val tick = frameTick.longValue
        if (tick < 0L) return@Canvas
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val t = state[0]
        val audio = state[1]

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslHolder != null) {
            val (shaderObj, agslBrush) = agslHolder
            RecapSilkApi33Bridge.updateUniforms(
                shaderObj = shaderObj,
                width = w,
                height = h,
                time = t,
                audio = audio,
                slide = slideFloat,
                base = base,
                silkA = silkA,
                silkB = silkB,
                silkC = silkC,
            )
            drawRect(brush = agslBrush)
        } else {
            drawRect(base)
            val rad = maxOf(w, h) * 0.65f
            translate(w * (0.78f + 0.10f * sin(t * 0.35f)), h * (0.20f + 0.08f * cos(t * 0.28f))) {
                drawCircle(brush = fallbackBrushes.first, radius = rad, center = Offset.Zero)
            }
            translate(w * (0.22f + 0.12f * cos(t * 0.30f)), h * (0.76f + 0.09f * sin(t * 0.32f))) {
                drawCircle(brush = fallbackBrushes.second, radius = rad, center = Offset.Zero)
            }
            translate(w * (0.52f + 0.14f * sin(t * 0.25f + 1.4f)), h * (0.48f + 0.08f * cos(t * 0.26f))) {
                drawCircle(brush = fallbackBrushes.third, radius = rad * 0.85f, center = Offset.Zero)
            }
        }
    }
}

@Composable
private fun MaskedReveal(
    active: Boolean,
    delayMs: Int = 0,
    travelDp: Float = 26f,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val prog = remember { Animatable(if (active) 0f else 1f) }
    LaunchedEffect(active) {
        if (active) {
            prog.snapTo(0f)
            if (delayMs > 0) delay(delayMs.toLong())
            prog.animateTo(1f, tween(durationMillis = 640, easing = ExpoEaseOut))
        } else {
            prog.snapTo(1f)
        }
    }
    Box(
        modifier = modifier
            .clipToBounds()
            .graphicsLayer {
                val p = prog.value
                translationY = (1f - p) * travelDp * density
                alpha = p.coerceIn(0f, 1f)
            },
    ) {
        content()
    }
}

@Composable
private fun rememberCountUp(target: Long, active: Boolean, durationMs: Int = 1150): Long {
    val anim = remember(target, active) { Animatable(0f) }
    LaunchedEffect(target, active) {
        if (active) {
            anim.snapTo(0f)
            anim.animateTo(
                targetValue = target.toFloat(),
                animationSpec = tween(durationMillis = durationMs, easing = ExpoEaseOut),
            )
        } else {
            anim.snapTo(target.toFloat())
        }
    }
    return anim.value.toLong()
}

@Composable
private fun RecapStoryTrack(
    selectedYear: Int,
    page: Int,
    hasData: Boolean,
    autoAdvanceBlocked: Boolean,
    accentColor: Color,
    onSelectPage: (Int) -> Unit,
    onAdvanceNext: () -> Unit,
) {
    var storyProgress by remember(selectedYear, page, hasData) { mutableFloatStateOf(0f) }

    LaunchedEffect(selectedYear, page, autoAdvanceBlocked, hasData) {
        if (autoAdvanceBlocked) return@LaunchedEffect
        val stepMs = 40L
        while (storyProgress < 1f) {
            delay(stepMs)
            storyProgress = (storyProgress + stepMs.toFloat() / STORY_SLIDE_MS.toFloat()).coerceAtMost(1f)
        }
        onAdvanceNext()
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (i in 0 until TOTAL_SLIDES) {
            val fillFrac = when {
                i < page -> 1f
                i == page -> if (hasData && !autoAdvanceBlocked) storyProgress.coerceIn(0.06f, 1f) else 1f
                else -> 0f
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.18f))
                    .clickable { onSelectPage(i) },
            ) {
                if (fillFrac > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fillFrac)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (i == page) accentColor else Color.White.copy(alpha = 0.88f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyRecapStage(
    year: Int,
    accent: Color,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    onSyncHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.height(18.dp))
        Text(
            text = "Your $year\nin sound is\nwarming up.",
            fontFamily = displayFont,
            fontSize = 42.sp,
            lineHeight = 45.sp,
            letterSpacing = (-1.6).sp,
            fontWeight = FontWeight.Black,
            color = INK_PRIMARY,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Play songs for 30 seconds or longer across Android and Desktop to build your annual recap.",
            fontFamily = bodyFont,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            color = INK_SECONDARY,
        )
        Spacer(Modifier.height(26.dp))
        Button(
            onClick = onSyncHistory,
            colors = ButtonDefaults.buttonColors(containerColor = INK_PRIMARY),
            shape = RoundedCornerShape(999.dp),
        ) {
            Icon(Icons.Rounded.Sync, contentDescription = null, tint = Color(0xFF090A0F))
            Spacer(Modifier.width(8.dp))
            Text("Sync Listening History", fontFamily = displayFont, color = Color(0xFF090A0F), fontWeight = FontWeight.ExtraBold)
        }
    }
}

// ============================================================================
// CHAPTER 0: OVERTURE — ALBUM ART GALLERY + TABULAR MINUTES COUNT-UP
// ============================================================================
@Composable
private fun OvertureMinutesSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
) {
    val shownMinutes = rememberCountUp(recap.totalMinutes.toLong(), active, durationMs = 1200)
    val days = recap.totalDaysTenths.toFloat() / 10f
    val mosaicCovers = remember(recap.topTracks, recap.topAlbums) {
        val urls = LinkedHashSet<String>()
        recap.topTracks.forEach { t -> t.thumbnailUrl?.takeIf { it.isNotBlank() }?.let(urls::add) }
        recap.topAlbums.forEach { a -> a.thumbnailUrl?.takeIf { it.isNotBlank() }?.let(urls::add) }
        urls.take(4)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        if (mosaicCovers.isNotEmpty()) {
            MaskedReveal(active = active, delayMs = 40, travelDp = 18f) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    mosaicCovers.forEachIndexed { idx, url ->
                        ArtworkThumb(
                            url = url,
                            size = 64.dp,
                            cornerRadius = 14.dp,
                            modifier = Modifier
                                .size(64.dp)
                                .shadow(12.dp, RoundedCornerShape(14.dp))
                                .clip(RoundedCornerShape(14.dp))
                                .border(0.8.dp, GLASS_RIM, RoundedCornerShape(14.dp))
                                .graphicsLayer {
                                    translationY = if (idx % 2 == 1) 6f * density else 0f
                                },
                        )
                    }
                }
            }
            Spacer(Modifier.height(26.dp))
        }

        MaskedReveal(active = active, delayMs = 90) {
            Text(
                text = "Your ${recap.year}, in sound",
                fontFamily = bodyFont,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = mood.accent,
            )
        }
        Spacer(Modifier.height(8.dp))

        MaskedReveal(active = active, delayMs = 150, travelDp = 32f) {
            Text(
                text = String.format(Locale.US, "%,d", shownMinutes),
                style = TextStyle(
                    fontFamily = displayFont,
                    fontSize = 76.sp,
                    lineHeight = 76.sp,
                    letterSpacing = (-3.0).sp,
                    fontWeight = FontWeight.Black,
                    color = INK_PRIMARY,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
            )
        }
        MaskedReveal(active = active, delayMs = 210) {
            Text(
                text = "minutes listened",
                fontFamily = displayFont,
                fontSize = 28.sp,
                lineHeight = 32.sp,
                letterSpacing = (-0.8).sp,
                fontWeight = FontWeight.ExtraBold,
                color = mood.accent,
            )
        }
        Spacer(Modifier.height(12.dp))
        MaskedReveal(active = active, delayMs = 270) {
            Text(
                text = String.format(
                    Locale.US,
                    "%.1f days of music across %,d plays and %d active days.",
                    days,
                    recap.totalPlays.toLong(),
                    recap.activeDays.toInt(),
                ),
                fontFamily = bodyFont,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                color = INK_SECONDARY,
            )
        }

        Spacer(Modifier.height(26.dp))

        // Balanced 3-column Frosted Glass Metric Strip (evenly weighted, centered, crisp hierarchy)
        MaskedReveal(active = active, delayMs = 340) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(GLASS_FILL)
                    .border(0.8.dp, GLASS_RIM, RoundedCornerShape(22.dp))
                    .padding(vertical = 18.dp, horizontal = 10.dp),
            ) {
                BalancedMetricCell("${recap.uniqueTracks}", "Songs", mood.accent, displayFont, bodyFont, Modifier.weight(1f))
                Box(Modifier.width(0.8.dp).height(42.dp).align(Alignment.CenterVertically).background(GLASS_RIM))
                BalancedMetricCell("${recap.uniqueArtists}", "Artists", INK_PRIMARY, displayFont, bodyFont, Modifier.weight(1f))
                Box(Modifier.width(0.8.dp).height(42.dp).align(Alignment.CenterVertically).background(GLASS_RIM))
                BalancedMetricCell("${recap.uniqueAlbums}", "Albums", INK_PRIMARY, displayFont, bodyFont, Modifier.weight(1f))
            }
        }

        recap.prevYearMinutes?.let { prev ->
            Spacer(Modifier.height(14.dp))
            val diff = recap.totalMinutes.toLong() - prev.toLong()
            val deltaTxt = when {
                prev.toLong() > 0L && diff >= 0 -> {
                    val pct = ((diff * 100L) / prev.toLong()).toInt()
                    "+$pct% compared to ${recap.year - 1} (${prev} min)"
                }
                prev.toLong() > 0L -> {
                    val pct = ((abs(diff) * 100L) / prev.toLong()).toInt()
                    "-$pct% compared to ${recap.year - 1} (${prev} min)"
                }
                else -> "${recap.year - 1}: $prev min"
            }
            Text(
                text = deltaTxt,
                fontFamily = monoFont,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = mood.secondary,
            )
        }
    }
}

@Composable
private fun BalancedMetricCell(
    value: String,
    label: String,
    valueColor: Color,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = TextStyle(
                fontFamily = displayFont,
                fontSize = 28.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.8).sp,
                color = valueColor,
                fontFeatureSettings = "tnum",
            ),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            fontFamily = bodyFont,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = INK_SECONDARY,
        )
    }
}

// ============================================================================
// CHAPTER 1: #1 SONG SPOTLIGHT (CLEAN DARK FROSTED GUESS -> CINEMATIC REVEAL)
// ============================================================================
@Composable
private fun TopSongSpotlightSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    pickedTrackId: String?,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
    onPick: (String) -> Unit,
    onPlayTop: (FfiRecapTrackStat) -> Unit,
) {
    val top = recap.topTracks.firstOrNull()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        if (top == null) {
            Text("No top track yet.", fontFamily = displayFont, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = INK_PRIMARY)
            return
        }

        val options = remember(recap.year, recap.topTracks) {
            val candidates = recap.topTracks.take(3)
            if (candidates.size <= 1) {
                candidates
            } else {
                val shift = (recap.year + top.title.hashCode()).let { abs(it) % candidates.size }
                List(candidates.size) { idx -> candidates[(idx + shift) % candidates.size] }
            }
        }

        AnimatedContent(
            targetState = pickedTrackId != null,
            transitionSpec = {
                (fadeIn(tween(420, easing = ExpoEaseOut)) + scaleIn(initialScale = 0.94f, animationSpec = tween(480, easing = ExpoEaseOut)))
                    .togetherWith(fadeOut(tween(220)))
            },
            label = "top_song_reveal",
        ) { revealed ->
            if (!revealed) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    MaskedReveal(active = active, delayMs = 60) {
                        Text(
                            text = "Most played track",
                            fontFamily = bodyFont,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = mood.accent,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    MaskedReveal(active = active, delayMs = 120) {
                        Text(
                            text = "Which track defined\nyour ${recap.year}?",
                            fontFamily = displayFont,
                            fontSize = 36.sp,
                            lineHeight = 40.sp,
                            letterSpacing = (-1.2).sp,
                            fontWeight = FontWeight.Black,
                            color = INK_PRIMARY,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    MaskedReveal(active = active, delayMs = 180) {
                        Text(
                            text = "You came back to it ${top.plays} times (${top.listenedMs.toLong() / 60_000L} min).",
                            fontFamily = bodyFont,
                            fontSize = 15.sp,
                            color = INK_SECONDARY,
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                    options.forEachIndexed { idx, cand ->
                        MaskedReveal(active = active, delayMs = 230 + idx * 70, travelDp = 18f) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(GLASS_FILL)
                                    .border(0.8.dp, GLASS_RIM, RoundedCornerShape(18.dp))
                                    .clickable { onPick(cand.trackId) }
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArtworkThumb(
                                    url = cand.thumbnailUrl,
                                    size = 46.dp,
                                    cornerRadius = 11.dp,
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(RoundedCornerShape(11.dp))
                                        .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(6.dp) else Modifier),
                                )
                                Spacer(Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cand.title,
                                        fontFamily = displayFont,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = INK_PRIMARY,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = cand.artist,
                                        fontFamily = bodyFont,
                                        fontSize = 13.sp,
                                        color = INK_SECONDARY,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = INK_TERTIARY,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                val guessedRight = pickedTrackId == top.trackId
                val firstPlayed = remember(top.firstPlayedAt) {
                    if (top.firstPlayedAt > 0L) {
                        SimpleDateFormat("MMM d", Locale.US).format(Date(top.firstPlayedAt * 1000L))
                    } else {
                        ""
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (guessedRight) "You knew it · #1 track of ${recap.year}" else "Your #1 track of ${recap.year}",
                        fontFamily = bodyFont,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = mood.accent,
                    )
                    Spacer(Modifier.height(22.dp))

                    // Studio Hero Artwork Card with soft elevated depth
                    ArtworkThumb(
                        url = top.thumbnailUrl,
                        size = 216.dp,
                        cornerRadius = 26.dp,
                        modifier = Modifier
                            .size(216.dp)
                            .shadow(28.dp, RoundedCornerShape(26.dp), ambientColor = mood.accent, spotColor = mood.accent)
                            .clip(RoundedCornerShape(26.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(26.dp)),
                    )

                    Spacer(Modifier.height(22.dp))
                    Text(
                        text = top.title,
                        fontFamily = displayFont,
                        fontSize = 30.sp,
                        lineHeight = 34.sp,
                        letterSpacing = (-1.0).sp,
                        fontWeight = FontWeight.Black,
                        color = INK_PRIMARY,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = top.artist,
                        fontFamily = bodyFont,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = mood.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = buildString {
                            append("${top.plays} plays · ${top.listenedMs.toLong() / 60_000L} min")
                            if (firstPlayed.isNotEmpty()) append(" · First played $firstPlayed")
                        },
                        fontFamily = monoFont,
                        fontSize = 12.sp,
                        color = INK_SECONDARY,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = { onPlayTop(top) },
                        colors = ButtonDefaults.buttonColors(containerColor = INK_PRIMARY),
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color(0xFF090A0F))
                        Spacer(Modifier.width(6.dp))
                        Text("Play Track", fontFamily = displayFont, color = Color(0xFF090A0F), fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }
    }
}

// ============================================================================
// CHAPTER 2: TOP 5 SONGS (SLEEK DARK FROSTED GLASS ROWS, COHESIVE SAPPHIRE)
// ============================================================================
@Composable
private fun TopSongsSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
    onPlayTrack: (FfiRecapTrackStat) -> Unit,
    onSavePlaylist: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        MaskedReveal(active = active, delayMs = 40) {
            Text(
                text = "On repeat",
                fontFamily = bodyFont,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = mood.accent,
            )
        }
        Spacer(Modifier.height(6.dp))
        MaskedReveal(active = active, delayMs = 90) {
            Text(
                text = "Your Top 5 Songs",
                fontFamily = displayFont,
                fontSize = 36.sp,
                lineHeight = 40.sp,
                letterSpacing = (-1.2).sp,
                fontWeight = FontWeight.Black,
                color = INK_PRIMARY,
            )
        }
        Spacer(Modifier.height(18.dp))

        val maxP = recap.topTracks.maxOfOrNull { it.plays.toLong() }?.coerceAtLeast(1L) ?: 1L
        recap.topTracks.take(5).forEachIndexed { idx, t ->
            val isFirst = idx == 0
            val barTarget = if (active) (t.plays.toFloat() / maxP.toFloat()).coerceIn(0.14f, 1f) else 0f
            val barAnim by animateFloatAsState(
                targetValue = barTarget,
                animationSpec = tween(durationMillis = 680 + idx * 90, easing = ExpoEaseOut),
                label = "top5_bar_$idx",
            )
            MaskedReveal(active = active, delayMs = 140 + idx * 60, travelDp = 18f) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isFirst) GLASS_FILL_STRONG else GLASS_FILL)
                        .border(
                            0.8.dp,
                            if (isFirst) mood.accent.copy(alpha = 0.45f) else GLASS_RIM,
                            RoundedCornerShape(18.dp),
                        )
                        .clickable { onPlayTrack(t) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${idx + 1}",
                        fontFamily = displayFont,
                        fontSize = if (isFirst) 20.sp else 16.sp,
                        fontWeight = FontWeight.Black,
                        color = if (isFirst) mood.accent else INK_TERTIARY,
                        modifier = Modifier.width(24.dp),
                    )
                    ArtworkThumb(
                        url = t.thumbnailUrl,
                        size = 48.dp,
                        cornerRadius = 11.dp,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = t.title,
                            fontFamily = displayFont,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = INK_PRIMARY,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = t.artist,
                            fontFamily = bodyFont,
                            fontSize = 12.sp,
                            color = INK_SECONDARY,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.5.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White.copy(alpha = 0.12f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(barAnim)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (isFirst) mood.accent else mood.secondary.copy(alpha = 0.80f)),
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "${t.plays}x",
                        style = TextStyle(
                            fontFamily = monoFont,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isFirst) mood.accent else INK_SECONDARY,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }

        if (recap.topTracks.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(GLASS_FILL_STRONG)
                    .border(0.8.dp, mood.accent.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                    .clickable { onSavePlaylist() },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = mood.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Save ${recap.year} Top Songs Playlist",
                        fontFamily = displayFont,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = INK_PRIMARY,
                    )
                }
            }
        }
    }
}

// ============================================================================
// CHAPTER 3: TOP ARTISTS EDITORIAL PORTRAIT CARD (ABYSSAL EMERALD, ZERO CLIP)
// ============================================================================
@Composable
private fun TopArtistsSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
) {
    val haptic = LocalHapticFeedback.current
    val artists = recap.topArtists.take(5)
    if (artists.isEmpty()) {
        Text(
            text = "Keep listening to crown your top artists.",
            fontFamily = displayFont,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = INK_PRIMARY,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        return
    }
    var selectedIdx by remember(recap.year) { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            MaskedReveal(active = active, delayMs = 40) {
                Text(
                    text = if (selectedIdx == 0) "Top artist of ${recap.year}" else "Rank #${selectedIdx + 1} artist",
                    fontFamily = bodyFont,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = mood.accent,
                )
            }
            Spacer(Modifier.height(14.dp))

            AnimatedContent(
                targetState = selectedIdx.coerceIn(0, artists.lastIndex),
                transitionSpec = {
                    (fadeIn(tween(300, easing = ExpoEaseOut)) + scaleIn(initialScale = 0.96f, animationSpec = tween(360, easing = ExpoEaseOut)))
                        .togetherWith(fadeOut(tween(180)))
                },
                label = "artist_portrait",
            ) { idx ->
                val a = artists[idx]
                val artUrl = a.thumbnailUrl
                    ?: recap.topTracks.firstOrNull { it.artist.equals(a.artist, ignoreCase = true) }?.thumbnailUrl
                    ?: recap.topAlbums.firstOrNull { it.artist.equals(a.artist, ignoreCase = true) }?.thumbnailUrl
                val sharePct = ((a.plays.toLong() * 100L) / recap.totalPlays.toLong().coerceAtLeast(1L)).coerceIn(1L, 100L)

                Column(modifier = Modifier.fillMaxWidth()) {
                    // Full-bleed dark editorial portrait card (Apple Music Replay style)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(248.dp)
                            .clip(RoundedCornerShape(26.dp))
                            .background(Color(0xFF0A1914))
                            .border(0.8.dp, GLASS_RIM, RoundedCornerShape(26.dp)),
                    ) {
                        if (!artUrl.isNullOrBlank()) {
                            ArtworkThumb(
                                url = artUrl,
                                size = 360.dp,
                                cornerRadius = 0.dp,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color.Black.copy(alpha = 0.14f),
                                        0.52f to Color.Black.copy(alpha = 0.45f),
                                        1.0f to Color(0xFF050F0D).copy(alpha = 0.96f),
                                    ),
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(20.dp),
                        ) {
                            Text(
                                text = "#${idx + 1} · $sharePct% of your plays",
                                fontFamily = monoFont,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = mood.accent,
                                letterSpacing = 0.8.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = a.artist,
                                fontFamily = displayFont,
                                fontSize = 34.sp,
                                lineHeight = 36.sp,
                                letterSpacing = (-1.2).sp,
                                fontWeight = FontWeight.Black,
                                color = INK_PRIMARY,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (a.topTrackTitle.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Most played: ${a.topTrackTitle}",
                                    fontFamily = bodyFont,
                                    fontSize = 13.sp,
                                    color = INK_SECONDARY,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(GLASS_FILL)
                            .border(0.8.dp, GLASS_RIM, RoundedCornerShape(20.dp))
                            .padding(vertical = 16.dp, horizontal = 8.dp),
                    ) {
                        BalancedMetricCell("${a.plays}", "Plays", mood.accent, displayFont, bodyFont, Modifier.weight(1f))
                        Box(Modifier.width(0.8.dp).height(38.dp).align(Alignment.CenterVertically).background(GLASS_RIM))
                        BalancedMetricCell("${a.listenedMs.toLong() / 60_000L}m", "Minutes", INK_PRIMARY, displayFont, bodyFont, Modifier.weight(1f))
                        Box(Modifier.width(0.8.dp).height(38.dp).align(Alignment.CenterVertically).background(GLASS_RIM))
                        BalancedMetricCell("${a.longestStreakDays}d", "Streak", mood.secondary, displayFont, bodyFont, Modifier.weight(1f))
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // Full edge-to-edge LazyRow with horizontal contentPadding (zero right-edge clipping!)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(artists) { idx, a ->
                val sel = idx == selectedIdx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (sel) mood.accent else GLASS_FILL)
                        .border(0.8.dp, if (sel) mood.accent else GLASS_RIM, RoundedCornerShape(999.dp))
                        .clickable {
                            selectedIdx = idx
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = "#${idx + 1} ${a.artist}",
                        fontFamily = displayFont,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (sel) Color(0xFF050F0D) else INK_PRIMARY,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// ============================================================================
// CHAPTER 4: 12-MONTH ARTIST EVOLUTION RACE (AVATARS + CLEAN MONTH TIMELINE)
// ============================================================================
@Composable
private fun ArtistEvolutionRaceSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val artists = recap.topArtists.take(5)
    if (artists.isEmpty()) {
        Text(
            text = "Play across more months to chart your artist race.",
            fontFamily = displayFont,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = INK_PRIMARY,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        return
    }

    val cumulative = remember(artists) {
        artists.map { a ->
            val arr = FloatArray(12)
            var sum = 0f
            for (m in 0 until 12) {
                sum += a.monthlyPlays.getOrNull(m)?.toFloat() ?: 0f
                arr[m] = sum
            }
            arr
        }
    }
    val lastActiveMonth = remember(cumulative) {
        var last = 11
        for (m in 11 downTo 1) {
            if (cumulative.any { it[m] > it[m - 1] }) {
                last = m
                break
            }
        }
        last.coerceAtLeast(1)
    }

    val raceMonth = remember(recap.year) { Animatable(0f) }
    LaunchedEffect(active, recap.year) {
        if (active) {
            raceMonth.snapTo(0f)
            raceMonth.animateTo(
                targetValue = lastActiveMonth.toFloat(),
                animationSpec = tween(durationMillis = 4400, easing = LinearEasing),
            )
        }
    }

    val curM = raceMonth.value.coerceIn(0f, 11f)
    val m0 = floor(curM).toInt().coerceIn(0, 11)
    val m1 = (m0 + 1).coerceAtMost(11)
    val frac = curM - m0

    val liveRows = artists.indices.map { idx ->
        val value = cumulative[idx][m0] + (cumulative[idx][m1] - cumulative[idx][m0]) * frac
        Triple(idx, artists[idx].artist, value)
    }
    val sorted = liveRows.sortedWith(compareByDescending<Triple<Int, String, Float>> { it.third }.thenBy { it.first })
    val rankByArtistIdx = IntArray(artists.size)
    sorted.forEachIndexed { rank, (artistIdx, _, _) -> rankByArtistIdx[artistIdx] = rank }
    val leaderVal = sorted.firstOrNull()?.third?.coerceAtLeast(1f) ?: 1f

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Artist evolution",
                        fontFamily = bodyFont,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = mood.accent,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = MONTH_FULL[curM.roundToInt().coerceIn(0, 11)],
                        fontFamily = displayFont,
                        fontSize = 36.sp,
                        lineHeight = 38.sp,
                        letterSpacing = (-1.2).sp,
                        fontWeight = FontWeight.Black,
                        color = INK_PRIMARY,
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(GLASS_FILL)
                        .border(0.8.dp, GLASS_RIM, RoundedCornerShape(999.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scope.launch {
                                raceMonth.snapTo(0f)
                                raceMonth.animateTo(lastActiveMonth.toFloat(), tween(4400, easing = LinearEasing))
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Replay, contentDescription = "Replay", tint = mood.accent, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Replay", fontFamily = bodyFont, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = INK_PRIMARY)
                }
            }

            Spacer(Modifier.height(18.dp))

            // Overtaking Artist Lanes with Real Cover Thumbnails
            val laneH = 62.dp
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(laneH * artists.size + 4.dp),
            ) {
                artists.forEachIndexed { artistIdx, artistStat ->
                    val rank = rankByArtistIdx[artistIdx]
                    val targetY by animateDpAsState(
                        targetValue = laneH * rank,
                        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                        label = "evo_lane_$artistIdx",
                    )
                    val score = liveRows[artistIdx].third
                    val barFrac = (score / leaderVal).coerceIn(0.06f, 1f)
                    val barTone = RACE_TONES[artistIdx % RACE_TONES.size]
                    val thumbUrl = artistStat.thumbnailUrl
                        ?: recap.topTracks.firstOrNull { it.artist.equals(artistStat.artist, ignoreCase = true) }?.thumbnailUrl

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset { IntOffset(0, targetY.roundToPx()) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ArtworkThumb(
                            url = thumbUrl,
                            size = 40.dp,
                            cornerRadius = 10.dp,
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = artistStat.artist,
                                    fontFamily = displayFont,
                                    fontSize = 14.sp,
                                    fontWeight = if (rank == 0) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    color = INK_PRIMARY,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                Text(
                                    text = "${score.roundToInt()}",
                                    style = TextStyle(
                                        fontFamily = monoFont,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = barTone,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color.White.copy(alpha = 0.10f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(barFrac)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(barTone.copy(alpha = if (rank == 0) 0.96f else 0.78f)),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Spacious edge-to-edge 3-letter Month Scrubber (`Jan`, `Feb`, ..., `Dec`)
        val activeMonth = curM.roundToInt().coerceIn(0, 11)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(MONTH_NAMES) { idx, name ->
                val sel = idx == activeMonth
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (sel) mood.accent else GLASS_FILL)
                        .border(0.8.dp, if (sel) mood.accent else GLASS_RIM, RoundedCornerShape(999.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scope.launch { raceMonth.animateTo(idx.toFloat(), tween(320, easing = ExpoEaseOut)) }
                        }
                        .padding(horizontal = 13.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = name,
                        fontFamily = bodyFont,
                        fontSize = 12.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                        color = if (sel) Color(0xFF080A11) else INK_SECONDARY,
                    )
                }
            }
        }
    }
}

// ============================================================================
// CHAPTER 5: TOP ALBUMS SHOWCASE (CLEAN SLEEVE GALLERY, ZERO CHEAP CLIP-ART)
// ============================================================================
@Composable
private fun TopAlbumsGallerySlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
) {
    val haptic = LocalHapticFeedback.current
    val albums = recap.topAlbums.take(5)
    if (albums.isEmpty()) {
        Text(
            text = "Album stats appear as full records are logged.",
            fontFamily = displayFont,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = INK_PRIMARY,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        return
    }
    var selectedIdx by remember(recap.year) { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            MaskedReveal(active = active, delayMs = 40) {
                Text(
                    text = "Most spun records",
                    fontFamily = bodyFont,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = mood.accent,
                )
            }
            Spacer(Modifier.height(14.dp))

            AnimatedContent(
                targetState = selectedIdx.coerceIn(0, albums.lastIndex),
                transitionSpec = {
                    (fadeIn(tween(300, easing = ExpoEaseOut)) + scaleIn(initialScale = 0.95f, animationSpec = tween(360, easing = ExpoEaseOut)))
                        .togetherWith(fadeOut(tween(180)))
                },
                label = "album_showcase",
            ) { idx ->
                val al = albums[idx]
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ArtworkThumb(
                        url = al.thumbnailUrl,
                        size = 212.dp,
                        cornerRadius = 24.dp,
                        modifier = Modifier
                            .size(212.dp)
                            .shadow(26.dp, RoundedCornerShape(24.dp), ambientColor = mood.accent, spotColor = mood.accent)
                            .clip(RoundedCornerShape(24.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(24.dp)),
                    )
                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = "#${idx + 1} · ${al.album}",
                        fontFamily = displayFont,
                        fontSize = 24.sp,
                        lineHeight = 28.sp,
                        letterSpacing = (-0.7).sp,
                        fontWeight = FontWeight.Black,
                        color = INK_PRIMARY,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = al.artist,
                        fontFamily = bodyFont,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = mood.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "${al.plays} plays · ${al.listenedMs.toLong() / 60_000L} min",
                        fontFamily = monoFont,
                        fontSize = 12.sp,
                        color = INK_SECONDARY,
                    )
                }
            }
        }

        Spacer(Modifier.height(22.dp))

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(albums) { idx, al ->
                val sel = idx == selectedIdx
                Column(
                    modifier = Modifier
                        .width(74.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (sel) GLASS_FILL_STRONG else GLASS_FILL)
                        .border(if (sel) 1.5.dp else 0.8.dp, if (sel) mood.accent else GLASS_RIM, RoundedCornerShape(16.dp))
                        .clickable {
                            selectedIdx = idx
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ArtworkThumb(url = al.thumbnailUrl, size = 58.dp, cornerRadius = 11.dp, modifier = Modifier.size(58.dp))
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "#${idx + 1}",
                        fontFamily = monoFont,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (sel) mood.accent else INK_SECONDARY,
                    )
                }
            }
        }
    }
}

// ============================================================================
// CHAPTER 6: LISTENING RHYTHM — SMOOTH 24H POLAR SPLINE & PERSONA
// ============================================================================
@Composable
private fun ListeningRhythmSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
) {
    val haptic = LocalHapticFeedback.current
    val peakHour = recap.peakHour.toInt().coerceIn(0, 23)
    var selectedHour by remember(recap.year) { mutableIntStateOf(peakHour) }
    val reveal by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 820, easing = ExpoEaseOut),
        label = "rhythm_reveal",
    )
    val hours = remember(recap.hourlyPlays) {
        List(24) { h -> recap.hourlyPlays.getOrNull(h)?.toLong() ?: 0L }
    }
    val maxH = remember(hours) { (hours.maxOrNull() ?: 1L).coerceAtLeast(1L) }
    val polarPath = remember { Path() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        MaskedReveal(active = active, delayMs = 40) {
            Text(
                text = "Your listening rhythm",
                fontFamily = bodyFont,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = mood.secondary,
            )
        }
        Spacer(Modifier.height(4.dp))
        MaskedReveal(active = active, delayMs = 100) {
            Text(
                text = recap.personaName,
                fontFamily = displayFont,
                fontSize = 38.sp,
                lineHeight = 40.sp,
                letterSpacing = (-1.4).sp,
                fontWeight = FontWeight.Black,
                color = INK_PRIMARY,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = recap.personaTagline,
            fontFamily = bodyFont,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = INK_SECONDARY,
        )

        Spacer(Modifier.height(14.dp))

        // Smooth Organic 24-Hour Polar Sound Wave (tap anywhere around dial to inspect hour)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .size(230.dp)
                    .pointerInput(Unit) {
                        detectTapGestures { pos ->
                            val dx = pos.x - size.width * 0.5f
                            val dy = pos.y - size.height * 0.5f
                            var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
                            if (deg < 0f) deg += 360f
                            val h = ((deg / 15f).roundToInt()) % 24
                            if (h != selectedHour) {
                                selectedHour = h
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
            ) {
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                val innerR = size.minDimension * 0.25f
                val maxAmp = size.minDimension * 0.21f

                // Subtle calibrated dial rings
                drawCircle(color = GLASS_FILL, radius = innerR, center = c)
                drawCircle(color = Color.White.copy(alpha = 0.14f), radius = innerR, center = c, style = Stroke(1.dp.toPx()))
                drawCircle(color = Color.White.copy(alpha = 0.08f), radius = innerR + maxAmp, center = c, style = Stroke(1.dp.toPx()))

                // Smooth closed polar area wave across all 24 hours
                polarPath.reset()
                val pts = Array(24) { h ->
                    val a = ((h * 15f) - 90f) * (PI.toFloat() / 180f)
                    val norm = (hours[h].toFloat() / maxH.toFloat()).coerceIn(0.06f, 1f) * reveal
                    val r = innerR + 4f + maxAmp * norm
                    Offset(c.x + cos(a) * r, c.y + sin(a) * r)
                }
                val startMid = Offset((pts[23].x + pts[0].x) * 0.5f, (pts[23].y + pts[0].y) * 0.5f)
                polarPath.moveTo(startMid.x, startMid.y)
                for (i in 0 until 24) {
                    val next = pts[(i + 1) % 24]
                    val mid = Offset((pts[i].x + next.x) * 0.5f, (pts[i].y + next.y) * 0.5f)
                    polarPath.quadraticTo(pts[i].x, pts[i].y, mid.x, mid.y)
                }
                polarPath.close()

                drawPath(
                    path = polarPath,
                    brush = Brush.radialGradient(
                        colors = listOf(mood.secondary.copy(alpha = 0.28f), mood.accent.copy(alpha = 0.14f)),
                        center = c,
                        radius = innerR + maxAmp,
                    ),
                )
                drawPath(
                    path = polarPath,
                    color = mood.secondary.copy(alpha = 0.85f),
                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
                )

                // Highlight selected hour marker dot + beam
                val selA = ((selectedHour * 15f) - 90f) * (PI.toFloat() / 180f)
                val selNorm = (hours[selectedHour].toFloat() / maxH.toFloat()).coerceIn(0.06f, 1f) * reveal
                val selPt = Offset(c.x + cos(selA) * (innerR + 4f + maxAmp * selNorm), c.y + sin(selA) * (innerR + 4f + maxAmp * selNorm))
                drawLine(
                    color = mood.accent.copy(alpha = 0.65f),
                    start = Offset(c.x + cos(selA) * innerR, c.y + sin(selA) * innerR),
                    end = selPt,
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(color = mood.accent.copy(alpha = 0.30f), radius = 10.dp.toPx(), center = selPt)
                drawCircle(color = mood.accent, radius = 4.5.dp.toPx(), center = selPt)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = String.format(Locale.US, "%02d:00", selectedHour),
                    style = TextStyle(
                        fontFamily = monoFont,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Black,
                        color = mood.accent,
                        fontFeatureSettings = "tnum",
                    ),
                )
                Text(
                    text = "${hours[selectedHour]} plays",
                    fontFamily = bodyFont,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = INK_PRIMARY,
                )
                val bandLabel = when (selectedHour) {
                    in 0..4 -> "Late night"
                    in 5..10 -> "Morning"
                    in 11..15 -> "Midday"
                    in 16..19 -> "Golden hour"
                    else -> "Evening"
                }
                Text(
                    text = bandLabel,
                    fontFamily = bodyFont,
                    fontSize = 11.sp,
                    color = INK_TERTIARY,
                )
            }
        }

        Text(
            text = "Tap the ring to explore hours · Peak at ${String.format(Locale.US, "%02d:00", peakHour)}",
            fontFamily = bodyFont,
            fontSize = 12.sp,
            color = INK_TERTIARY,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        val totalW = (recap.weekdayPlays.toLong() + recap.weekendPlays.toLong()).coerceAtLeast(1L)
        val wdFrac = (recap.weekdayPlays.toFloat() / totalW.toFloat()).coerceIn(0.10f, 0.90f)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Weekdays · ${recap.weekdayPlays}", fontFamily = bodyFont, fontSize = 12.sp, color = mood.accent, fontWeight = FontWeight.SemiBold)
            Text("Weekends · ${recap.weekendPlays}", fontFamily = bodyFont, fontSize = 12.sp, color = mood.secondary, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))) {
            Box(modifier = Modifier.weight(wdFrac).fillMaxHeight().background(mood.accent))
            Box(modifier = Modifier.weight(1f - wdFrac).fillMaxHeight().background(mood.secondary))
        }
    }
}

// ============================================================================
// CHAPTER 7: YOUR YEAR IN CHAPTERS (SOUND ERAS TIMELINE)
// ============================================================================
@Composable
private fun SoundErasSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
    onPlayEra: (FfiRecapEra) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        MaskedReveal(active = active, delayMs = 40) {
            Text(
                text = "Sound chapters",
                fontFamily = bodyFont,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = mood.accent,
            )
        }
        Spacer(Modifier.height(6.dp))
        MaskedReveal(active = active, delayMs = 90) {
            Text(
                text = "How your sound\nevolved.",
                fontFamily = displayFont,
                fontSize = 36.sp,
                lineHeight = 40.sp,
                letterSpacing = (-1.2).sp,
                fontWeight = FontWeight.Black,
                color = INK_PRIMARY,
            )
        }
        Spacer(Modifier.height(18.dp))

        if (recap.eras.isEmpty()) {
            Text("Play across more months to unlock your sound chapters.", fontFamily = bodyFont, fontSize = 15.sp, color = INK_SECONDARY)
            return
        }

        recap.eras.forEachIndexed { idx, era ->
            val eraThumb = era.thumbnailUrl
                ?: recap.topTracks.firstOrNull { it.artist.equals(era.topArtist, ignoreCase = true) }?.thumbnailUrl
            val playable = era.topTrackId.isNotBlank() || era.topTrackTitle.isNotBlank()

            MaskedReveal(active = active, delayMs = 150 + idx * 80, travelDp = 20f) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(GLASS_FILL)
                        .border(0.8.dp, GLASS_RIM, RoundedCornerShape(20.dp))
                        .clickable(enabled = playable) { onPlayEra(era) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(url = eraThumb, size = 60.dp, cornerRadius = 13.dp, modifier = Modifier.size(60.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${era.monthRange} · ${era.plays} plays",
                            fontFamily = monoFont,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = mood.accent,
                        )
                        Spacer(Modifier.height(3.dp))
                        val trackHeadline = when {
                            era.topTrackTitle.isNotBlank() && era.topTrackArtist.isNotBlank() ->
                                "${era.topTrackTitle} · ${era.topTrackArtist}"
                            era.topTrackTitle.isNotBlank() -> era.topTrackTitle
                            else -> era.topArtist
                        }
                        Text(
                            text = trackHeadline,
                            fontFamily = displayFont,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = INK_PRIMARY,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = era.vibeTagline,
                            fontFamily = bodyFont,
                            fontSize = 12.sp,
                            color = INK_SECONDARY,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (playable) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(GLASS_FILL_STRONG)
                                .border(0.8.dp, GLASS_RIM, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play chapter",
                                tint = INK_PRIMARY,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// CHAPTER 8: TASTE PROFILE, STREAKS & MONTHLY PULSE (DARK FROSTED BENTO)
// ============================================================================
@Composable
private fun TasteProfileAndStreaksSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
) {
    val haptic = LocalHapticFeedback.current
    val peakMonthIdx = (recap.peakMonth.toInt() - 1).coerceIn(0, 11)
    var selectedMonth by remember(recap.year) { mutableIntStateOf(peakMonthIdx) }
    val targetRep = (recap.replayPct.toFloat() / 100f).coerceIn(0.10f, 0.90f)
    val animRep by animateFloatAsState(
        targetValue = if (active) targetRep else 0.5f,
        animationSpec = tween(durationMillis = 760, easing = ExpoEaseOut),
        label = "taste_split",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        MaskedReveal(active = active, delayMs = 40) {
            Text(
                text = "Listening profile",
                fontFamily = bodyFont,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = mood.accent,
            )
        }
        Spacer(Modifier.height(4.dp))
        MaskedReveal(active = active, delayMs = 100) {
            Text(
                text = recap.clubName,
                fontFamily = displayFont,
                fontSize = 36.sp,
                lineHeight = 40.sp,
                letterSpacing = (-1.2).sp,
                fontWeight = FontWeight.Black,
                color = INK_PRIMARY,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = recap.clubTagline,
            fontFamily = bodyFont,
            fontSize = 14.sp,
            color = INK_SECONDARY,
        )

        Spacer(Modifier.height(18.dp))

        // Replay vs Discovery Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(GLASS_FILL)
                .border(0.8.dp, GLASS_RIM, RoundedCornerShape(20.dp))
                .padding(16.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("${recap.replayPct}%", fontFamily = displayFont, fontSize = 24.sp, fontWeight = FontWeight.Black, color = mood.accent)
                    Text("Replay favorites", fontFamily = bodyFont, fontSize = 12.sp, color = INK_SECONDARY)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${recap.discoveryPct}%", fontFamily = displayFont, fontSize = 24.sp, fontWeight = FontWeight.Black, color = mood.secondary)
                    Text("New discovery", fontFamily = bodyFont, fontSize = 12.sp, color = INK_SECONDARY)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))) {
                Box(modifier = Modifier.weight(animRep).fillMaxHeight().background(mood.accent))
                Box(modifier = Modifier.weight((1f - animRep).coerceAtLeast(0.05f)).fillMaxHeight().background(mood.secondary))
            }
        }

        Spacer(Modifier.height(14.dp))

        // Interactive 12-Month Sound Pulse
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(GLASS_FILL)
                .border(0.8.dp, GLASS_RIM, RoundedCornerShape(20.dp))
                .padding(14.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Monthly pulse", fontFamily = bodyFont, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = INK_PRIMARY)
                Text(
                    text = "${MONTH_NAMES[selectedMonth]} · ${recap.monthlyMinutes.getOrNull(selectedMonth) ?: 0} min",
                    fontFamily = monoFont,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = mood.accent,
                )
            }
            Spacer(Modifier.height(12.dp))
            val maxM = recap.monthlyMinutes.maxOfOrNull { it.toLong() }?.coerceAtLeast(1L) ?: 1L
            Row(
                modifier = Modifier.fillMaxWidth().height(98.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                recap.monthlyMinutes.take(12).forEachIndexed { idx, mins ->
                    val target = if (active) (mins.toFloat() / maxM.toFloat()).coerceIn(0.08f, 1f) else 0.05f
                    val animH by animateFloatAsState(
                        targetValue = target,
                        animationSpec = tween(560 + idx * 28, easing = ExpoEaseOut),
                        label = "pulse_bar_$idx",
                    )
                    val isSel = idx == selectedMonth
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable {
                                selectedMonth = idx
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                        verticalArrangement = Arrangement.Bottom,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(animH * 0.78f)
                                .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                .background(
                                    when {
                                        isSel -> mood.secondary
                                        idx == peakMonthIdx -> mood.accent
                                        else -> Color.White.copy(alpha = 0.24f)
                                    },
                                ),
                        )
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = MONTH_NAMES[idx].take(1),
                            fontFamily = monoFont,
                            fontSize = 10.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSel) mood.secondary else INK_TERTIARY,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Streak + Biggest Day strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(GLASS_FILL)
                .border(0.8.dp, GLASS_RIM, RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.LocalFireDepartment, contentDescription = null, tint = mood.secondary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${recap.longestStreakDays}-day streak · ${recap.activeDays} active days",
                    fontFamily = displayFont,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = INK_PRIMARY,
                )
                if (recap.biggestDayDate.isNotBlank()) {
                    Text(
                        text = "Biggest day: ${recap.biggestDayDate} (${recap.biggestDayMinutes} min)",
                        fontFamily = bodyFont,
                        fontSize = 12.sp,
                        color = INK_SECONDARY,
                    )
                }
            }
        }
    }
}

// ============================================================================
// CHAPTER 9: DARK STUDIO POSTER EXPORT & FINALE
// ============================================================================
@Composable
private fun SharePosterFinaleSlide(
    recap: FfiAnnualRecap,
    mood: RecapMood,
    active: Boolean,
    selectedTheme: RecapPosterTheme,
    displayFont: FontFamily,
    bodyFont: FontFamily,
    monoFont: FontFamily,
    onSelectTheme: (RecapPosterTheme) -> Unit,
    onSyncHistory: () -> Unit,
    onSavePlaylist: () -> Unit,
    onSharePoster: () -> Unit,
) {
    val heroArtUrl = recap.topTracks.firstOrNull()?.thumbnailUrl
        ?: recap.topAlbums.firstOrNull()?.thumbnailUrl
        ?: recap.topArtists.firstOrNull()?.thumbnailUrl

    val cardTop = Color(selectedTheme.bgTopArgb)
    val cardBot = Color(selectedTheme.bgBotArgb)
    val cardAccent = Color(selectedTheme.accentArgb)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        MaskedReveal(active = active, delayMs = 40) {
            Text(
                text = "Share your ${recap.year}",
                fontFamily = bodyFont,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = mood.accent,
            )
        }
        Spacer(Modifier.height(12.dp))

        // Live Studio Share Card Preview (mirrors exact 1080x1920 dark luxury PNG)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(Brush.verticalGradient(listOf(cardTop, cardBot)))
                .border(1.dp, cardAccent.copy(alpha = 0.40f), RoundedCornerShape(26.dp)),
        ) {
            if (!heroArtUrl.isNullOrBlank()) {
                ArtworkThumb(
                    url = heroArtUrl,
                    size = 320.dp,
                    cornerRadius = 0.dp,
                    modifier = Modifier
                        .matchParentSize()
                        .alpha(0.18f)
                        .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(26.dp) else Modifier),
                )
            }
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "FERRIC · ${recap.year}",
                        fontFamily = monoFont,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = cardAccent,
                    )
                    Text(
                        text = selectedTheme.label,
                        fontFamily = bodyFont,
                        fontSize = 11.sp,
                        color = INK_SECONDARY,
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = String.format(Locale.US, "%,d", recap.totalMinutes.toLong()),
                            style = TextStyle(
                                fontFamily = displayFont,
                                fontSize = 42.sp,
                                lineHeight = 42.sp,
                                letterSpacing = (-1.6).sp,
                                fontWeight = FontWeight.Black,
                                color = INK_PRIMARY,
                                fontFeatureSettings = "tnum",
                            ),
                            maxLines = 1,
                        )
                        Text(
                            text = "minutes listened",
                            fontFamily = bodyFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = cardAccent,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "${recap.personaName} · ${recap.longestStreakDays}d streak",
                            fontFamily = bodyFont,
                            fontSize = 12.sp,
                            color = INK_SECONDARY,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    ArtworkThumb(
                        url = heroArtUrl,
                        size = 92.dp,
                        cornerRadius = 16.dp,
                        modifier = Modifier
                            .size(92.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .border(0.8.dp, GLASS_RIM, RoundedCornerShape(16.dp)),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.28f))
                        .border(0.8.dp, GLASS_RIM, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("TOP SONG", fontFamily = monoFont, fontSize = 9.sp, color = cardAccent, fontWeight = FontWeight.Bold)
                        Text(
                            text = recap.topTracks.firstOrNull()?.title ?: "—",
                            fontFamily = displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = INK_PRIMARY,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                        Text("TOP ARTIST", fontFamily = monoFont, fontSize = 9.sp, color = cardAccent, fontWeight = FontWeight.Bold)
                        Text(
                            text = recap.topArtists.firstOrNull()?.artist ?: "—",
                            fontFamily = displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = INK_PRIMARY,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // 4 Refined Dark Colorway Swatches
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RecapPosterTheme.entries.forEach { theme ->
                val sel = theme == selectedTheme
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (sel) GLASS_FILL_STRONG else GLASS_FILL)
                        .border(if (sel) 1.4.dp else 0.8.dp, if (sel) Color(theme.accentArgb) else GLASS_RIM, RoundedCornerShape(12.dp))
                        .clickable { onSelectTheme(theme) }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(Color(theme.orbAArgb)),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = theme.label,
                        fontFamily = bodyFont,
                        fontSize = 11.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                        color = INK_PRIMARY,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        Button(
            onClick = onSharePoster,
            colors = ButtonDefaults.buttonColors(containerColor = INK_PRIMARY),
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth().height(50.dp),
        ) {
            Icon(Icons.Rounded.Share, contentDescription = null, tint = Color(0xFF090A0F))
            Spacer(Modifier.width(8.dp))
            Text("Share Poster (PNG)", fontFamily = displayFont, color = Color(0xFF090A0F), fontWeight = FontWeight.ExtraBold)
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (recap.topTracks.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(GLASS_FILL)
                        .border(0.8.dp, GLASS_RIM, RoundedCornerShape(999.dp))
                        .clickable { onSavePlaylist() },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = INK_PRIMARY, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save Playlist", fontFamily = bodyFont, fontSize = 13.sp, color = INK_PRIMARY, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Box(
                modifier = Modifier
                    .weight(0.7f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(GLASS_FILL)
                    .border(0.8.dp, GLASS_RIM, RoundedCornerShape(999.dp))
                    .clickable { onSyncHistory() },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Sync, contentDescription = null, tint = INK_SECONDARY, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sync", fontFamily = bodyFont, fontSize = 13.sp, color = INK_SECONDARY, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
