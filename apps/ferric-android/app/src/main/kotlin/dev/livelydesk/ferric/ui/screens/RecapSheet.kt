package dev.livelydesk.ferric.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.livelydesk.ferric.ui.components.ArtworkThumb
import dev.livelydesk.ferric.ui.theme.blockUnderlyingTouches
import dev.livelydesk.ferric.util.RecapPosterRenderer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.ferric_mobile_ffi.FfiAnnualRecap
import uniffi.ferric_mobile_ffi.FfiRecapTrackStat
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private val MONTH_LABELS = listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")
private val MONTH_NAMES = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private const val TOTAL_SLIDES = 10
private const val STORY_SLIDE_MS = 7800L

private data class ChapterPalette(
    val bgTop: Color,
    val bgMid: Color,
    val bgBot: Color,
    val pop: Color,
    val secondary: Color,
    val cardFill: Color,
)

private val CHAPTER_PALETTES = listOf(
    // 0: Opening Overture — Electric Cobalt + Acid Lime + Coral
    ChapterPalette(Color(0xFF070B2A), Color(0xFF101D5C), Color(0xFF0A0D24), Color(0xFFC8FF2E), Color(0xFFFF4D5A), Color(0x261B2B72)),
    // 1: Top Song Quiz — Obsidian Ink + Vivid Tangerine + Cream
    ChapterPalette(Color(0xFF16080B), Color(0xFF3E120C), Color(0xFF12070A), Color(0xFFFF6B2B), Color(0xFFFFE082), Color(0x295A1F14)),
    // 2: Top 5 Songs — Deep Magenta Plum + Hot Flamingo + Sunlit Gold
    ChapterPalette(Color(0xFF1B0424), Color(0xFF470B4E), Color(0xFF13041A), Color(0xFFFF3E8A), Color(0xFFFFD23F), Color(0x2962146E)),
    // 3: Top Artists Podium — Forest Emerald + Neon Mint + Crisp White
    ChapterPalette(Color(0xFF041A15), Color(0xFF0A3D31), Color(0xFF051310), Color(0xFF2BF29C), Color(0xFF9BFFCE), Color(0x28105242)),
    // 4: 12-Month Artist Sprint — Midnight Indigo + Electric Cyan + Solar Yellow
    ChapterPalette(Color(0xFF080A21), Color(0xFF11254D), Color(0xFF070A1A), Color(0xFF36E2FF), Color(0xFFFFE14D), Color(0x2817376E)),
    // 5: Top Albums Vinyl Shelf — Espresso Bronze + Burnt Amber + Warm Cream
    ChapterPalette(Color(0xFF1A0D07), Color(0xFF472310), Color(0xFF130905), Color(0xFFFF9B42), Color(0xFFFFE5B8), Color(0x29663419)),
    // 6: Persona & Monthly Pulse — Deep Ultraviolet + Orchid Neon + Ice Aqua
    ChapterPalette(Color(0xFF14072B), Color(0xFF33126B), Color(0xFF0E0520), Color(0xFFD57BFF), Color(0xFF6FFFE9), Color(0x294B1F8F)),
    // 7: Your Sound Eras — Sunset Vermilion + Peach Coral + Soft Rose
    ChapterPalette(Color(0xFF220810), Color(0xFF561829), Color(0xFF16050B), Color(0xFFFF7A5C), Color(0xFFFFC4D0), Color(0x2975243A)),
    // 8: Wrapped Club & Discovery — Cyber Deep Sea + Electric Teal + Tangerine
    ChapterPalette(Color(0xFF041620), Color(0xFF0C3A4E), Color(0xFF041018), Color(0xFF00F5D4), Color(0xFFFF7849), Color(0x2811506B)),
    // 9: Grand Finale — Obsidian Gold + Liquid Gold + Ferric Ember
    ChapterPalette(Color(0xFF0C0A0F), Color(0xFF2D1E10), Color(0xFF0A080C), Color(0xFFFFD166), Color(0xFFFF5A2C), Color(0x2A473018)),
)

private class ConfettiPool(val count: Int = 52) {
    val x = FloatArray(count)
    val y = FloatArray(count)
    val vx = FloatArray(count)
    val vy = FloatArray(count)
    val rot = FloatArray(count)
    val vRot = FloatArray(count)
    val w = FloatArray(count)
    val h = FloatArray(count)
    val color = IntArray(count)
    var lifeSec = 0f

    fun trigger(seed: Int, popArgb: Int, secArgb: Int) {
        val rng = Random(seed)
        val colors = intArrayOf(
            popArgb,
            secArgb,
            0xFFFFFFFF.toInt(),
            0xFFFFD166.toInt(),
            0xFF36E2FF.toInt(),
            0xFFFF3E8A.toInt(),
        )
        for (i in 0 until count) {
            x[i] = 0.5f + (rng.nextFloat() - 0.5f) * 0.14f
            y[i] = 0.42f + (rng.nextFloat() - 0.5f) * 0.08f
            val angle = -PI.toFloat() * (0.12f + rng.nextFloat() * 0.76f)
            val spd = 0.34f + rng.nextFloat() * 0.68f
            vx[i] = cos(angle) * spd
            vy[i] = sin(angle) * spd - 0.16f
            rot[i] = rng.nextFloat() * 360f
            vRot[i] = (if (rng.nextBoolean()) 1f else -1f) * (140f + rng.nextFloat() * 240f)
            w[i] = 7f + rng.nextFloat() * 9f
            h[i] = 4f + rng.nextFloat() * 6f
            color[i] = colors[i % colors.size]
        }
        lifeSec = 2.6f
    }

    fun step(dt: Float) {
        if (lifeSec <= 0f) return
        lifeSec = (lifeSec - dt).coerceAtLeast(0f)
        for (i in 0 until count) {
            x[i] += vx[i] * dt
            y[i] += vy[i] * dt
            vx[i] *= (1f - 0.55f * dt).coerceAtLeast(0.85f)
            vy[i] += 0.85f * dt
            rot[i] = (rot[i] + vRot[i] * dt) % 360f
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecapSheet(
    recap: FfiAnnualRecap?,
    selectedYear: Int,
    onSelectYear: (Int) -> Unit,
    onSaveTopPlaylist: (Int) -> Unit,
    onPlayTrack: (FfiRecapTrackStat) -> Unit,
    onSyncHistory: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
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
    val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val pagerState = rememberPagerState(pageCount = { TOTAL_SLIDES })
    var quizPickedTrackId by remember(selectedYear) { mutableStateOf<String?>(null) }
    var storyPaused by remember { mutableStateOf(false) }
    var holdPaused by remember { mutableStateOf(false) }
    val confetti = remember { ConfettiPool() }

    LaunchedEffect(selectedYear) {
        onSelectYear(selectedYear)
    }

    val page = pagerState.currentPage.coerceIn(0, CHAPTER_PALETTES.lastIndex)
    val chapter = CHAPTER_PALETTES[page]
    val animBgTop by animateColorAsState(chapter.bgTop, tween(520), label = "recap_bg_top")
    val animBgMid by animateColorAsState(chapter.bgMid, tween(520), label = "recap_bg_mid")
    val animBgBot by animateColorAsState(chapter.bgBot, tween(520), label = "recap_bg_bot")
    val animPop by animateColorAsState(chapter.pop, tween(480), label = "recap_pop")
    val animSec by animateColorAsState(chapter.secondary, tween(480), label = "recap_sec")

    val hasData = recap != null && recap.totalPlays.toLong() > 0L

    // Subtle haptic pulse + finale confetti burst when landing on slide 9
    LaunchedEffect(page, hasData) {
        if (hasData && page == TOTAL_SLIDES - 1) {
            confetti.trigger(selectedYear * 31 + 9, chapter.pop.toArgb(), chapter.secondary.toArgb())
        }
    }

    // Smooth Spotify-Wrapped style auto-advance story timer (pauses in background, on Quiz before answer, hold, or manual pause)
    val autoAdvanceBlocked = !hasData ||
        !isResumed ||
        storyPaused ||
        holdPaused ||
        pagerState.isScrollInProgress ||
        (page == 1 && quizPickedTrackId == null && recap.topTracks.isNotEmpty()) ||
        page >= TOTAL_SLIDES - 1

    val slideBg = Brush.verticalGradient(listOf(animBgTop, animBgMid, animBgBot))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockUnderlyingTouches()
            .background(slideBg)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    holdPaused = true
                    waitForUpOrCancellation()
                    holdPaused = false
                }
            },
    ) {
        // Layer 0: 60-120Hz Kinetic Editorial Backdrop Canvas + Confetti Engine
        RecapKineticBackdrop(
            page = page,
            isResumed = isResumed,
            popColor = animPop,
            secondaryColor = animSec,
            confetti = confetti,
            modifier = Modifier.fillMaxSize(),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Story Progress Bars isolated in leaf composable so 25Hz progress ticks never recompose HorizontalPager
            RecapStoryProgressRow(
                selectedYear = selectedYear,
                page = page,
                hasData = hasData,
                autoAdvanceBlocked = autoAdvanceBlocked,
                popColor = animPop,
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

            // Editorial Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onSelectYear((selectedYear - 1).coerceAtLeast(2020)) }) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous year", tint = Color.White)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(1.dp, animPop.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = "WRAPPED · $selectedYear",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.2.sp,
                            maxLines = 1,
                        )
                    }
                    IconButton(
                        onClick = { onSelectYear((selectedYear + 1).coerceAtMost(currentYear)) },
                        enabled = selectedYear < currentYear,
                    ) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = "Next year",
                            tint = if (selectedYear < currentYear) Color.White else Color.White.copy(alpha = 0.30f),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasData) {
                        IconButton(onClick = { storyPaused = !storyPaused }) {
                            Icon(
                                imageVector = if (storyPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = if (storyPaused) "Resume story" else "Pause story",
                                tint = Color.White,
                            )
                        }
                    }
                    IconButton(onClick = onSyncHistory) {
                        Icon(Icons.Rounded.Sync, contentDescription = "Sync history", tint = Color.White)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close recap", tint = Color.White)
                    }
                }
            }

            if (!hasData) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = animPop,
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "Your $selectedYear story is warming up",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Play songs for 30s+ across Android and Desktop to unlock your full interactive Year in Sound.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFD6DAE8),
                    )
                    Spacer(Modifier.height(22.dp))
                    val ink = if (animPop.luminance() > 0.45f) Color.Black else Color.White
                    Button(
                        onClick = onSyncHistory,
                        colors = ButtonDefaults.buttonColors(containerColor = animPop),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, tint = ink)
                        Spacer(Modifier.width(8.dp))
                        Text("Sync History Now", color = ink, fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { p ->
                        val pPal = CHAPTER_PALETTES[p.coerceIn(0, CHAPTER_PALETTES.lastIndex)]
                        val isCurrent = p == pagerState.currentPage
                        val pageOffset = ((pagerState.currentPage - p) + pagerState.currentPageOffsetFraction)
                            .coerceIn(-1f, 1f)
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val absOff = abs(pageOffset)
                                    val sc = 1f - absOff * 0.08f
                                    scaleX = sc
                                    scaleY = sc
                                    alpha = (1f - absOff * 0.45f).coerceIn(0.25f, 1f)
                                    rotationY = pageOffset * -10f
                                    cameraDistance = 14f * density
                                }
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 22.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            when (p) {
                                0 -> OverviewSlide(recap, pPal, isCurrent)
                                1 -> TopSongQuizSlide(
                                    recap = recap,
                                    pal = pPal,
                                    pickedTrackId = quizPickedTrackId,
                                    onPick = { pickedId ->
                                        quizPickedTrackId = pickedId
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        confetti.trigger(
                                            pickedId.hashCode() xor selectedYear,
                                            pPal.pop.toArgb(),
                                            pPal.secondary.toArgb(),
                                        )
                                    },
                                    onPlayTop = { top ->
                                        onPlayTrack(top)
                                        onToast("Playing #1: ${top.title}")
                                    },
                                )
                                2 -> TopSongsSlide(
                                    recap = recap,
                                    pal = pPal,
                                    active = isCurrent,
                                    onPlayTrack = { track ->
                                        onPlayTrack(track)
                                        onToast("Playing: ${track.title}")
                                    },
                                    onSavePlaylist = { onSaveTopPlaylist(recap.year) },
                                )
                                3 -> TopArtistsSlide(recap, pPal, isCurrent)
                                4 -> ArtistSprintSlide(recap, pPal, isCurrent)
                                5 -> TopAlbumsSlide(recap, pPal, isCurrent)
                                6 -> MonthlyPulseSlide(recap, pPal, isCurrent)
                                7 -> ErasSlide(recap, pPal, isCurrent)
                                8 -> ClubAndDiscoverySlide(recap, pPal, isCurrent)
                                else -> StreaksAndShareSlide(
                                    recap = recap,
                                    pal = pPal,
                                    active = isCurrent,
                                    onSavePlaylist = { onSaveTopPlaylist(recap.year) },
                                    onSharePoster = {
                                        scope.launch {
                                            RecapPosterRenderer.shareRecapPoster(context, recap, pPal.pop.toArgb())
                                                .onFailure { err -> onToast("Share failed: ${err.message}") }
                                        }
                                    },
                                )
                            }
                        }
                    }

                    // Thin edge tap zones (left 28.dp = Prev, right 28.dp = Next) leaving center 100% interactive
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(26.dp)
                            .fillMaxHeight()
                            .clickable(
                                enabled = page > 0,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch { pagerState.animateScrollToPage((page - 1).coerceAtLeast(0)) }
                                },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(26.dp)
                            .fillMaxHeight()
                            .clickable(
                                enabled = page < TOTAL_SLIDES - 1,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch { pagerState.animateScrollToPage((page + 1).coerceAtMost(TOTAL_SLIDES - 1)) }
                                },
                            ),
                    )
                }
            }

            // Bottom Navigation Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch { pagerState.animateScrollToPage((page - 1).coerceAtLeast(0)) }
                    },
                    enabled = page > 0,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text("Back", color = if (page > 0) Color.White else Color.White.copy(alpha = 0.35f))
                }
                Text(
                    text = "${page + 1} / $TOTAL_SLIDES",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.80f),
                    fontWeight = FontWeight.Bold,
                )
                val popInk = if (animPop.luminance() > 0.45f) Color.Black else Color.White
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (page >= TOTAL_SLIDES - 1) {
                            onDismiss()
                        } else {
                            scope.launch { pagerState.animateScrollToPage(page + 1) }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = animPop),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = if (page >= TOTAL_SLIDES - 1) "Finish" else "Next",
                        color = popInk,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecapStoryProgressRow(
    selectedYear: Int,
    page: Int,
    hasData: Boolean,
    autoAdvanceBlocked: Boolean,
    popColor: Color,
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
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (i in 0 until TOTAL_SLIDES) {
            val fillFrac = when {
                i < page -> 1f
                i == page -> if (hasData && page < TOTAL_SLIDES - 1) storyProgress.coerceIn(0.06f, 1f) else 1f
                else -> 0f
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.22f))
                    .clickable { onSelectPage(i) },
            ) {
                if (fillFrac > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fillFrac)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (i == page) popColor else Color.White),
                    )
                }
            }
        }
    }
}

@Composable
private fun RecapKineticBackdrop(
    page: Int,
    isResumed: Boolean,
    popColor: Color,
    secondaryColor: Color,
    confetti: ConfettiPool,
    modifier: Modifier = Modifier,
) {
    val frameTick = remember { mutableLongStateOf(0L) }
    val elapsedState = remember { floatArrayOf(0f) }
    val wavePath = remember { Path() }
    val sweepBrush = remember(popColor) {
        Brush.horizontalGradient(
            listOf(Color.Transparent, popColor.copy(alpha = 0.22f), Color.Transparent),
            startX = -130f,
            endX = 130f,
        )
    }
    val spotlightCache = remember { arrayOf<Any?>(null, -1f, 0) }

    LaunchedEffect(isResumed) {
        if (!isResumed) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last == 0L) {
                    last = now
                    return@withFrameNanos
                }
                val dt = ((now - last).coerceIn(1_000_000L, 50_000_000L)) / 1_000_000_000f
                last = now
                elapsedState[0] = (elapsedState[0] + dt) % 6283f
                confetti.step(dt)
                frameTick.longValue++
            }
        }
    }

    Canvas(modifier = modifier) {
        val tick = frameTick.longValue
        if (tick < 0L) return@Canvas
        val t = elapsedState[0]
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        // Soft ambient upper spotlight (cached origin-centered RadialGradient translated per frame -> 0 allocs)
        val spotRadius = w * 0.72f
        val popArgb = popColor.toArgb()
        if (spotlightCache[0] == null || spotlightCache[1] != spotRadius || spotlightCache[2] != popArgb) {
            spotlightCache[0] = Brush.radialGradient(
                colors = listOf(popColor.copy(alpha = 0.24f), Color.Transparent),
                center = Offset.Zero,
                radius = spotRadius,
            )
            spotlightCache[1] = spotRadius
            spotlightCache[2] = popArgb
        }
        val spotBrush = spotlightCache[0] as Brush
        translate(
            left = w * (0.78f + 0.08f * sin(t * 0.4f)),
            top = h * (0.18f + 0.05f * cos(t * 0.3f)),
        ) {
            drawCircle(
                brush = spotBrush,
                radius = spotRadius,
                center = Offset.Zero,
            )
        }

        when (page) {
            0 -> {
                // Concentric rotating vinyl grooves + acoustic rings
                val cx = w * 0.88f
                val cy = h * 0.24f
                for (r in 1..8) {
                    val rad = w * (0.14f + r * 0.095f) + sin(t * 1.4f + r * 0.7f) * 6f
                    drawCircle(
                        color = (if (r % 2 == 0) popColor else secondaryColor).copy(alpha = 0.14f - r * 0.01f),
                        radius = rad,
                        center = Offset(cx, cy),
                        style = Stroke(width = if (r % 3 == 0) 2.8f else 1.3f),
                    )
                }
            }
            1 -> {
                // High-voltage rotating festival sunburst rays
                val cx = w * 0.5f
                val cy = h * 0.44f
                val rayCount = 16
                rotate(degrees = (t * 7f) % 360f, pivot = Offset(cx, cy)) {
                    for (k in 0 until rayCount) {
                        val a = k * (2f * PI.toFloat() / rayCount)
                        val ex = cx + cos(a) * h
                        val ey = cy + sin(a) * h
                        drawLine(
                            color = (if (k % 2 == 0) popColor else secondaryColor).copy(alpha = 0.09f),
                            start = Offset(cx, cy),
                            end = Offset(ex, ey),
                            strokeWidth = 22f,
                        )
                    }
                }
            }
            2 -> {
                // Animated equalizer bars rising softly at the bottom third
                val bars = 14
                val barW = w / bars
                for (i in 0 until bars) {
                    val wave = 0.25f + 0.75f * (0.5f + 0.5f * sin(t * (2.2f + (i % 4) * 0.5f) + i * 0.8f))
                    val bh = h * 0.16f * wave
                    drawRect(
                        color = (if (i % 2 == 0) popColor else secondaryColor).copy(alpha = 0.09f),
                        topLeft = Offset(i * barW + 4f, h - bh),
                        size = Size((barW - 8f).coerceAtLeast(2f), bh),
                    )
                }
            }
            3, 4 -> {
                // Sweeping orbital speed arcs & racetrack grid
                for (i in 0 until 7) {
                    val y = h * (0.16f + i * 0.12f)
                    drawLine(
                        color = Color.White.copy(alpha = 0.055f),
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1.2f,
                    )
                }
                val sweepX = ((t * 140f) % (w + 260f)) - 130f
                translate(left = sweepX, top = 0f) {
                    drawLine(
                        brush = sweepBrush,
                        start = Offset(-130f, h * 0.30f),
                        end = Offset(130f, h * 0.30f),
                        strokeWidth = 4f,
                    )
                }
            }
            5 -> {
                // Giant vinyl silhouette slowly spinning in lower-right
                val cx = w * 0.92f
                val cy = h * 0.78f
                val outer = w * 0.55f
                drawCircle(color = Color.Black.copy(alpha = 0.32f), radius = outer, center = Offset(cx, cy))
                for (g in 1..6) {
                    drawCircle(
                        color = popColor.copy(alpha = 0.12f),
                        radius = outer * (0.42f + g * 0.09f),
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.4f),
                    )
                }
                drawCircle(color = secondaryColor.copy(alpha = 0.26f), radius = outer * 0.24f, center = Offset(cx, cy))
            }
            6 -> {
                // 24-hour clock orbital arcs
                val cx = w * 0.5f
                val cy = h * 0.36f
                val r = w * 0.42f
                drawCircle(color = Color.White.copy(alpha = 0.08f), radius = r, center = Offset(cx, cy), style = Stroke(2f))
                rotate(degrees = (t * 12f) % 360f, pivot = Offset(cx, cy)) {
                    drawArc(
                        color = popColor.copy(alpha = 0.28f),
                        startAngle = 0f,
                        sweepAngle = 115f,
                        useCenter = false,
                        topLeft = Offset(cx - r, cy - r),
                        size = Size(r * 2f, r * 2f),
                        style = Stroke(width = 5f, cap = StrokeCap.Round),
                    )
                }
            }
            7 -> {
                // Flowing 3-band soundwave curves
                for (band in 0..2) {
                    wavePath.reset()
                    val baseY = h * (0.28f + band * 0.24f)
                    wavePath.moveTo(0f, baseY)
                    val steps = 20
                    for (s in 1..steps) {
                        val x = (s / steps.toFloat()) * w
                        val y = baseY + sin(s * 0.55f + t * (1.2f + band * 0.3f) + band * 1.9f) * 28f
                        wavePath.lineTo(x, y)
                    }
                    drawPath(
                        path = wavePath,
                        color = (if (band == 1) secondaryColor else popColor).copy(alpha = 0.15f),
                        style = Stroke(width = 3.5f),
                    )
                }
            }
            8 -> {
                // Rotating geometric diamond club crest
                val cx = w * 0.80f
                val cy = h * 0.22f
                for (k in 0..2) {
                    val sz = w * (0.20f + k * 0.11f)
                    rotate(degrees = (45f + t * (8f - k * 3f)) % 360f, pivot = Offset(cx, cy)) {
                        drawRect(
                            color = (if (k == 1) secondaryColor else popColor).copy(alpha = 0.14f),
                            topLeft = Offset(cx - sz * 0.5f, cy - sz * 0.5f),
                            size = Size(sz, sz),
                            style = Stroke(width = 2.4f),
                        )
                    }
                }
            }
            else -> {
                // Rising celebratory golden embers
                for (i in 0 until 18) {
                    val u = ((t * (0.14f + (i % 5) * 0.03f) + i * 0.17f) % 1f)
                    val ex = w * (((i * 67) % 94) / 100f + 0.03f) + sin(t * 1.6f + i) * 14f
                    val ey = h * (1.05f - u * 1.15f)
                    val alpha = sin(u * PI.toFloat()).coerceIn(0f, 1f) * 0.45f
                    drawCircle(
                        color = (if (i % 2 == 0) popColor else secondaryColor).copy(alpha = alpha),
                        radius = (2.5f + (i % 4) * 1.6f) * density,
                        center = Offset(ex, ey),
                    )
                }
            }
        }

        // Confetti burst layer (active on Quiz answer & Finale!)
        if (confetti.lifeSec > 0f) {
            val fade = (confetti.lifeSec / 0.7f).coerceIn(0f, 1f)
            for (i in 0 until confetti.count) {
                val px = confetti.x[i] * w
                val py = confetti.y[i] * h
                if (py < -40f || py > h + 40f) continue
                val rw = confetti.w[i] * density
                val rh = confetti.h[i] * density
                rotate(degrees = confetti.rot[i], pivot = Offset(px, py)) {
                    drawRect(
                        color = Color(confetti.color[i]).copy(alpha = 0.94f * fade),
                        topLeft = Offset(px - rw * 0.5f, py - rh * 0.5f),
                        size = Size(rw, rh),
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberCountUp(target: Long, active: Boolean, durationMs: Int = 950): Long {
    val anim = remember(target, active) { Animatable(0f) }
    LaunchedEffect(target, active) {
        if (active) {
            anim.snapTo(0f)
            anim.animateTo(
                targetValue = target.toFloat(),
                animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
            )
        } else {
            anim.snapTo(target.toFloat())
        }
    }
    return anim.value.toLong()
}

@Composable
private fun ChapterPill(label: String, pop: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(pop.copy(alpha = 0.18f))
            .border(1.dp, pop.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = pop,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.4.sp,
        )
    }
}

@Composable
private fun OverviewSlide(recap: FfiAnnualRecap, pal: ChapterPalette, active: Boolean) {
    val shownMinutes = rememberCountUp(recap.totalMinutes.toLong(), active, durationMs = 1100)
    val days = recap.totalDaysTenths.toFloat() / 10f

    ChapterPill("CHAPTER 01 · YOUR YEAR IN SOUND", pal.pop)
    Spacer(Modifier.height(18.dp))
    Text(
        text = String.format(Locale.US, "%,d", shownMinutes),
        fontSize = 66.sp,
        lineHeight = 68.sp,
        color = Color.White,
        fontWeight = FontWeight.Black,
    )
    Text(
        text = "minutes of pure sound in ${recap.year}",
        style = MaterialTheme.typography.headlineSmall,
        color = pal.pop,
        fontWeight = FontWeight.Bold,
    )
    Spacer(Modifier.height(16.dp))
    Text(
        text = String.format(
            Locale.US,
            "That equals %.1f nonstop days across %,d plays.",
            days,
            recap.totalPlays.toLong(),
        ),
        style = MaterialTheme.typography.bodyLarge,
        color = Color.White.copy(alpha = 0.88f),
    )
    Spacer(Modifier.height(22.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatTile(
            value = "${recap.uniqueTracks}",
            label = "SONGS",
            accent = pal.pop,
            fill = pal.cardFill,
            modifier = Modifier.weight(1f),
        )
        StatTile(
            value = "${recap.uniqueArtists}",
            label = "ARTISTS",
            accent = pal.secondary,
            fill = pal.cardFill,
            modifier = Modifier.weight(1f),
        )
        StatTile(
            value = "${recap.uniqueAlbums}",
            label = "ALBUMS",
            accent = Color.White,
            fill = pal.cardFill,
            modifier = Modifier.weight(1f),
        )
    }
    recap.prevYearMinutes?.let { prev ->
        Spacer(Modifier.height(16.dp))
        val diff = recap.totalMinutes.toLong() - prev.toLong()
        val deltaTxt = when {
            prev.toLong() > 0L && diff >= 0 -> {
                val pct = ((diff * 100L) / prev.toLong()).toInt()
                "+$pct% more than ${recap.year - 1} (${prev} min)"
            }
            prev.toLong() > 0L -> {
                val pct = ((abs(diff) * 100L) / prev.toLong()).toInt()
                "-$pct% vs ${recap.year - 1} (${prev} min)"
            }
            else -> "Previous year: $prev min"
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(pal.secondary.copy(alpha = 0.20f))
                .border(1.dp, pal.secondary.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 9.dp),
        ) {
            Text(deltaTxt, style = MaterialTheme.typography.labelLarge, color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun StatTile(
    value: String,
    label: String,
    accent: Color,
    fill: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(fill)
            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
            .padding(vertical = 14.dp, horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, style = MaterialTheme.typography.headlineMedium, color = accent, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(2.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.78f), letterSpacing = 1.sp)
    }
}

@Composable
private fun TopSongQuizSlide(
    recap: FfiAnnualRecap,
    pal: ChapterPalette,
    pickedTrackId: String?,
    onPick: (String) -> Unit,
    onPlayTop: (FfiRecapTrackStat) -> Unit,
) {
    val top = recap.topTracks.firstOrNull()
    ChapterPill("CHAPTER 02 · TOP SONG QUIZ", pal.pop)
    Spacer(Modifier.height(14.dp))
    if (top == null) {
        Text("No top song yet.", style = MaterialTheme.typography.headlineSmall, color = Color.White)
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
            (fadeIn(tween(320)) + scaleIn(initialScale = 0.90f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)))
                .togetherWith(fadeOut(tween(180)))
        },
        label = "quiz_reveal",
    ) { revealed ->
        if (!revealed) {
            Column {
                Text(
                    text = "Which track ruled your ${recap.year}?",
                    style = MaterialTheme.typography.headlineLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Black,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Hint: It racked up ${top.plays} plays. Tap your guess to reveal!",
                    style = MaterialTheme.typography.bodyMedium,
                    color = pal.secondary,
                )
                Spacer(Modifier.height(20.dp))
                val badges = listOf("A", "B", "C")
                options.forEachIndexed { idx, cand ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .border(1.2.dp, pal.pop.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                            .clickable { onPick(cand.trackId) }
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(pal.pop),
                            contentAlignment = Alignment.Center,
                        ) {
                            val badgeInk = if (pal.pop.luminance() > 0.45f) Color.Black else Color.White
                            Text(badges.getOrElse(idx) { "?" }, color = badgeInk, fontWeight = FontWeight.Black)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cand.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = cand.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        } else {
            val nailedIt = pickedTrackId == top.trackId
            val infinite = rememberInfiniteTransition(label = "vinyl_spin")
            val spinDegState = infinite.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart),
                label = "vinyl_deg",
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (nailedIt) "SPOT ON! YOU KNOW YOUR OBSESSION." else "PLOT TWIST — YOUR #1 ANTHEM WAS:",
                    style = MaterialTheme.typography.labelLarge,
                    color = pal.secondary,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(18.dp))
                // Album Sleeve + Spinning Vinyl peeking from the right
                Box(
                    modifier = Modifier.width(236.dp).height(184.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(164.dp)
                            .graphicsLayer { rotationZ = spinDegState.value }
                            .clip(CircleShape)
                            .background(Color(0xFF0A0B0E))
                            .border(2.dp, pal.pop.copy(alpha = 0.55f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(pal.pop),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(Color.Black))
                        }
                    }
                    ArtworkThumb(
                        url = top.thumbnailUrl,
                        size = 180.dp,
                        cornerRadius = 22.dp,
                        modifier = Modifier
                            .size(180.dp)
                            .shadow(20.dp, RoundedCornerShape(22.dp))
                            .clip(RoundedCornerShape(22.dp))
                            .border(1.5.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(22.dp)),
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = top.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Black,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = top.artist,
                    style = MaterialTheme.typography.titleLarge,
                    color = pal.pop,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "${top.plays} plays  ·  ${top.listenedMs.toLong() / 60_000L} minutes listened",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                )
                Spacer(Modifier.height(16.dp))
                val ink = if (pal.pop.luminance() > 0.45f) Color.Black else Color.White
                Button(
                    onClick = { onPlayTop(top) },
                    colors = ButtonDefaults.buttonColors(containerColor = pal.pop),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = ink)
                    Spacer(Modifier.width(6.dp))
                    Text("Play #1 Song Now", color = ink, fontWeight = FontWeight.ExtraBold)
                }
            }
        }
    }
}

@Composable
private fun TopSongsSlide(
    recap: FfiAnnualRecap,
    pal: ChapterPalette,
    active: Boolean,
    onPlayTrack: (FfiRecapTrackStat) -> Unit,
    onSavePlaylist: () -> Unit,
) {
    ChapterPill("CHAPTER 03 · YOUR TOP 5 SONGS", pal.pop)
    Spacer(Modifier.height(14.dp))
    val maxP = recap.topTracks.maxOfOrNull { it.plays.toLong() }?.coerceAtLeast(1L) ?: 1L
    recap.topTracks.take(5).forEachIndexed { idx, t ->
        val barTarget = if (active) (t.plays.toFloat() / maxP.toFloat()).coerceIn(0.12f, 1f) else 0f
        val barAnim by animateFloatAsState(
            targetValue = barTarget,
            animationSpec = tween(durationMillis = 680 + idx * 110, easing = FastOutSlowInEasing),
            label = "top_song_bar_$idx",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (idx == 0) pal.pop.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.08f))
                .border(
                    1.dp,
                    if (idx == 0) pal.pop.copy(alpha = 0.60f) else Color.White.copy(alpha = 0.12f),
                    RoundedCornerShape(16.dp),
                )
                .clickable { onPlayTrack(t) }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${idx + 1}",
                fontSize = if (idx == 0) 24.sp else 18.sp,
                fontWeight = FontWeight.Black,
                color = if (idx == 0) pal.secondary else pal.pop,
                modifier = Modifier.width(26.dp),
            )
            ArtworkThumb(
                url = t.thumbnailUrl,
                size = 46.dp,
                cornerRadius = 10.dp,
                modifier = Modifier.size(46.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = t.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = t.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.14f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(barAnim)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (idx == 0) pal.secondary else pal.pop),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${t.plays}x",
                style = MaterialTheme.typography.labelLarge,
                color = if (idx == 0) pal.secondary else pal.pop,
                fontWeight = FontWeight.ExtraBold,
            )
        }
    }
    if (recap.topTracks.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        val ink = if (pal.pop.luminance() > 0.45f) Color.Black else Color.White
        Button(
            onClick = onSavePlaylist,
            colors = ButtonDefaults.buttonColors(containerColor = pal.pop),
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = ink)
            Spacer(Modifier.width(8.dp))
            Text("Save ${recap.year} Top Songs Playlist", color = ink, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
private fun TopArtistsSlide(recap: FfiAnnualRecap, pal: ChapterPalette, active: Boolean) {
    ChapterPill("CHAPTER 04 · TOP ARTISTS & LOYALTY", pal.pop)
    Spacer(Modifier.height(14.dp))
    val hero = recap.topArtists.firstOrNull()
    if (hero != null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(pal.pop.copy(alpha = 0.18f))
                .border(1.5.dp, pal.pop.copy(alpha = 0.65f), RoundedCornerShape(22.dp))
                .padding(18.dp),
        ) {
            Text("#1 ARTIST OF ${recap.year}", style = MaterialTheme.typography.labelMedium, color = pal.pop, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(4.dp))
            Text(
                text = hero.artist,
                style = MaterialTheme.typography.headlineLarge,
                color = Color.White,
                fontWeight = FontWeight.Black,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${hero.plays} plays  ·  ${hero.listenedMs.toLong() / 60_000L} min  ·  ${hero.longestStreakDays}-day loyalty streak",
                style = MaterialTheme.typography.bodyMedium,
                color = pal.secondary,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(14.dp))
    }
    val maxP = recap.topArtists.maxOfOrNull { it.plays.toLong() }?.coerceAtLeast(1L) ?: 1L
    recap.topArtists.drop(1).take(4).forEachIndexed { idx, a ->
        val fracTarget = if (active) (a.plays.toFloat() / maxP.toFloat()).coerceIn(0.08f, 1f) else 0f
        val animFrac by animateFloatAsState(
            targetValue = fracTarget,
            animationSpec = tween(640 + idx * 120, easing = FastOutSlowInEasing),
            label = "artist_bar_$idx",
        )
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "#${idx + 2}  ${a.artist}",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text(
                    text = "${a.plays}x · ${a.longestStreakDays}d",
                    style = MaterialTheme.typography.labelMedium,
                    color = pal.pop,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(5.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color.White.copy(alpha = 0.14f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animFrac)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(pal.pop),
                )
            }
        }
    }
}

@Composable
private fun ArtistSprintSlide(recap: FfiAnnualRecap, pal: ChapterPalette, active: Boolean) {
    val haptic = LocalHapticFeedback.current
    val artist = recap.topArtists.firstOrNull()
    ChapterPill("CHAPTER 05 · 12-MONTH SPRINT", pal.pop)
    Spacer(Modifier.height(12.dp))
    if (artist == null) {
        Text("Keep listening to chart your monthly artist sprint.", style = MaterialTheme.typography.bodyLarge, color = Color.White)
        return
    }
    val peakIdx = remember(artist) {
        artist.monthlyPlays.indices.maxByOrNull { artist.monthlyPlays[it].toLong() } ?: 0
    }
    var selectedIdx by remember(artist.artist) { mutableIntStateOf(peakIdx) }
    Text(
        text = artist.artist,
        style = MaterialTheme.typography.headlineLarge,
        color = Color.White,
        fontWeight = FontWeight.Black,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(6.dp))
    val selCount = artist.monthlyPlays.getOrNull(selectedIdx)?.toLong() ?: 0L
    Text(
        text = "${MONTH_NAMES[selectedIdx.coerceIn(0, 11)]}: $selCount plays · Tap any month bar",
        style = MaterialTheme.typography.titleSmall,
        color = pal.secondary,
        fontWeight = FontWeight.Bold,
    )
    Spacer(Modifier.height(22.dp))
    val maxM = artist.monthlyPlays.maxOfOrNull { it.toLong() }?.coerceAtLeast(1L) ?: 1L
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(190.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        artist.monthlyPlays.take(12).forEachIndexed { idx, count ->
            val targetFrac = if (active) (count.toFloat() / maxM.toFloat()).coerceIn(0.06f, 1f) else 0.04f
            val animH by animateFloatAsState(
                targetValue = targetFrac,
                animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessLow),
                label = "sprint_bar_$idx",
            )
            val isSel = idx == selectedIdx
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable {
                        selectedIdx = idx
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(animH * 0.84f)
                        .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                        .background(
                            when {
                                isSel -> pal.secondary
                                count.toLong() > 0L -> pal.pop
                                else -> Color.White.copy(alpha = 0.14f)
                            },
                        ),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = MONTH_LABELS[idx],
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSel) pal.secondary else Color.White.copy(alpha = 0.72f),
                    fontWeight = if (isSel) FontWeight.Black else FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun TopAlbumsSlide(recap: FfiAnnualRecap, pal: ChapterPalette, active: Boolean) {
    ChapterPill("CHAPTER 06 · TOP ALBUMS SHELF", pal.pop)
    Spacer(Modifier.height(14.dp))
    if (recap.topAlbums.isEmpty()) {
        Text("Album breakdowns appear as metadata is recorded.", style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.82f))
        return
    }
    val hero = recap.topAlbums.first()
    val infinite = rememberInfiniteTransition(label = "album_vinyl")
    val spinDegState = infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(11000, easing = LinearEasing), RepeatMode.Restart),
        label = "album_spin",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(pal.pop.copy(alpha = 0.16f))
            .border(1.2.dp, pal.pop.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(126.dp).height(100.dp), contentAlignment = Alignment.CenterStart) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(88.dp)
                    .graphicsLayer { rotationZ = if (active) spinDegState.value else 0f }
                    .clip(CircleShape)
                    .background(Color(0xFF0B0B0D))
                    .border(1.5.dp, pal.pop.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(pal.pop))
            }
            ArtworkThumb(
                url = hero.thumbnailUrl,
                size = 98.dp,
                cornerRadius = 14.dp,
                modifier = Modifier.size(98.dp).shadow(12.dp, RoundedCornerShape(14.dp)),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text("#1 ALBUM", style = MaterialTheme.typography.labelSmall, color = pal.secondary, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(3.dp))
            Text(
                text = hero.album,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                fontWeight = FontWeight.Black,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(hero.artist, style = MaterialTheme.typography.bodyMedium, color = pal.pop, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text("${hero.plays} plays · ${hero.listenedMs.toLong() / 60_000L} min", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.78f))
        }
    }
    Spacer(Modifier.height(12.dp))
    recap.topAlbums.drop(1).take(4).forEachIndexed { idx, al ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("#${idx + 2}", style = MaterialTheme.typography.titleSmall, color = pal.pop, fontWeight = FontWeight.Black, modifier = Modifier.width(30.dp))
            ArtworkThumb(url = al.thumbnailUrl, size = 40.dp, cornerRadius = 8.dp, modifier = Modifier.size(40.dp))
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(al.album, style = MaterialTheme.typography.titleSmall, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(al.artist, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("${al.plays}x", style = MaterialTheme.typography.labelLarge, color = pal.secondary, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MonthlyPulseSlide(recap: FfiAnnualRecap, pal: ChapterPalette, active: Boolean) {
    val haptic = LocalHapticFeedback.current
    val peakMonthIdx = (recap.peakMonth.toInt() - 1).coerceIn(0, 11)
    var selectedMonth by remember(recap.year) { mutableIntStateOf(peakMonthIdx) }
    val peakHourText = String.format(Locale.US, "%02d:00", recap.peakHour.toInt())

    ChapterPill("CHAPTER 07 · PERSONA & PULSE", pal.pop)
    Spacer(Modifier.height(12.dp))
    Text(recap.personaName, style = MaterialTheme.typography.displaySmall, color = Color.White, fontWeight = FontWeight.Black)
    Spacer(Modifier.height(4.dp))
    Text(recap.personaTagline, style = MaterialTheme.typography.bodyMedium, color = pal.secondary)
    Spacer(Modifier.height(14.dp))

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile(
            value = peakHourText,
            label = "PEAK HOUR",
            accent = pal.secondary,
            fill = pal.cardFill,
            modifier = Modifier.weight(1f),
        )
        StatTile(
            value = MONTH_NAMES[selectedMonth.coerceIn(0, 11)],
            label = "${recap.monthlyMinutes.getOrNull(selectedMonth) ?: 0} MIN",
            accent = pal.pop,
            fill = pal.cardFill,
            modifier = Modifier.weight(1f),
        )
    }
    Spacer(Modifier.height(14.dp))

    val maxM = recap.monthlyMinutes.maxOfOrNull { it.toLong() }?.coerceAtLeast(1L) ?: 1L
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(132.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        recap.monthlyMinutes.take(12).forEachIndexed { idx, mins ->
            val target = if (active) (mins.toFloat() / maxM.toFloat()).coerceIn(0.06f, 1f) else 0.04f
            val animH by animateFloatAsState(
                targetValue = target,
                animationSpec = tween(540 + idx * 35, easing = FastOutSlowInEasing),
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
                        .fillMaxHeight(animH * 0.80f)
                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                        .background(
                            when {
                                isSel -> pal.secondary
                                idx == peakMonthIdx -> pal.pop
                                else -> Color.White.copy(alpha = 0.28f)
                            },
                        ),
                )
                Spacer(Modifier.height(4.dp))
                Text(MONTH_LABELS[idx], style = MaterialTheme.typography.labelSmall, color = if (isSel) pal.secondary else Color.White.copy(alpha = 0.7f))
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    val totalW = (recap.weekdayPlays.toLong() + recap.weekendPlays.toLong()).coerceAtLeast(1L)
    val wdFrac = (recap.weekdayPlays.toFloat() / totalW.toFloat()).coerceIn(0.08f, 0.92f)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Weekdays ${recap.weekdayPlays}", style = MaterialTheme.typography.labelMedium, color = pal.pop, fontWeight = FontWeight.Bold)
        Text("Weekends ${recap.weekendPlays}", style = MaterialTheme.typography.labelMedium, color = pal.secondary, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(5.dp))
    Row(modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))) {
        Box(modifier = Modifier.weight(wdFrac).fillMaxHeight().background(pal.pop))
        Box(modifier = Modifier.weight(1f - wdFrac).fillMaxHeight().background(pal.secondary))
    }
}

@Composable
private fun ErasSlide(recap: FfiAnnualRecap, pal: ChapterPalette, active: Boolean) {
    ChapterPill("CHAPTER 08 · YOUR SOUND ERAS", pal.pop)
    Spacer(Modifier.height(14.dp))
    if (recap.eras.isEmpty()) {
        Text("Keep listening across more months to unlock your musical eras.", style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.85f))
        return
    }
    val eraColors = listOf(Color(0xFFFF8FA3), Color(0xFFFFB703), Color(0xFF48CAE4))
    recap.eras.forEachIndexed { idx, era ->
        val accent = eraColors[idx % eraColors.size]
        val shift by animateFloatAsState(
            targetValue = if (active) 0f else 28f,
            animationSpec = tween(420 + idx * 140, easing = FastOutSlowInEasing),
            label = "era_slide_$idx",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset(x = shift.dp)
                .padding(vertical = 6.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White.copy(alpha = 0.09f))
                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(18.dp)),
        ) {
            Box(
                modifier = Modifier
                    .width(6.dp)
                    .height(94.dp)
                    .background(accent),
            )
            Column(modifier = Modifier.padding(14.dp).weight(1f)) {
                Text("${era.label.uppercase(Locale.US)}  ·  ${era.monthRange}", style = MaterialTheme.typography.labelSmall, color = accent, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                Spacer(Modifier.height(4.dp))
                val eraHeadline = if (era.topTrackTitle.isNotBlank()) "${era.topArtist} — ${era.topTrackTitle}" else era.topArtist
                Text(eraHeadline, style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                Text("${era.vibeTagline} (${era.plays} plays)", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.78f))
            }
        }
    }
}

@Composable
private fun ClubAndDiscoverySlide(recap: FfiAnnualRecap, pal: ChapterPalette, active: Boolean) {
    ChapterPill("CHAPTER 09 · WRAPPED CLUB", pal.pop)
    Spacer(Modifier.height(14.dp))
    // Bespoke Club Crest Badge
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(62.dp)) {
            val c = Offset(size.width * 0.5f, size.height * 0.5f)
            val r = size.minDimension * 0.45f
            drawCircle(color = pal.pop.copy(alpha = 0.22f), radius = r, center = c)
            drawCircle(color = pal.pop, radius = r, center = c, style = Stroke(width = 3.5f))
            rotate(45f, pivot = c) {
                drawRect(
                    color = pal.secondary,
                    topLeft = Offset(c.x - r * 0.44f, c.y - r * 0.44f),
                    size = Size(r * 0.88f, r * 0.88f),
                    style = Stroke(width = 3f),
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(recap.clubName, style = MaterialTheme.typography.headlineMedium, color = Color.White, fontWeight = FontWeight.Black)
            Text(recap.clubTagline, style = MaterialTheme.typography.bodyMedium, color = pal.secondary)
        }
    }
    Spacer(Modifier.height(26.dp))
    Text("REPLAY VS. DISCOVERY", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.80f), letterSpacing = 1.2.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(10.dp))
    val targetRep = (recap.replayPct.toFloat() / 100f).coerceIn(0.08f, 0.92f)
    val animRep by animateFloatAsState(
        targetValue = if (active) targetRep else 0.5f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessLow),
        label = "replay_split",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .clip(RoundedCornerShape(11.dp))
            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(11.dp)),
    ) {
        Box(modifier = Modifier.weight(animRep).fillMaxHeight().background(pal.pop))
        Box(modifier = Modifier.weight((1f - animRep).coerceAtLeast(0.05f)).fillMaxHeight().background(pal.secondary))
    }
    Spacer(Modifier.height(10.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Column {
            Text("${recap.replayPct}%", style = MaterialTheme.typography.headlineSmall, color = pal.pop, fontWeight = FontWeight.Black)
            Text("Comfort Replay", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.78f))
        }
        Column(horizontalAlignment = Alignment.End) {
            Text("${recap.discoveryPct}%", style = MaterialTheme.typography.headlineSmall, color = pal.secondary, fontWeight = FontWeight.Black)
            Text("New Discovery", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.78f))
        }
    }
}

@Composable
private fun StreaksAndShareSlide(
    recap: FfiAnnualRecap,
    pal: ChapterPalette,
    active: Boolean,
    onSavePlaylist: () -> Unit,
    onSharePoster: () -> Unit,
) {
    val shownStreak = rememberCountUp(recap.longestStreakDays.toLong(), active, durationMs = 850)
    ChapterPill("CHAPTER 10 · FINALE & SHARE", pal.pop)
    Spacer(Modifier.height(14.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(pal.pop.copy(alpha = 0.16f))
            .border(1.2.dp, pal.pop.copy(alpha = 0.60f), RoundedCornerShape(22.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.LocalFireDepartment,
            contentDescription = null,
            tint = pal.secondary,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column {
            Text("$shownStreak-day longest streak", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Black)
            Text(
                text = "Current: ${recap.currentStreakDays}d  ·  ${recap.activeDays} active days",
                style = MaterialTheme.typography.bodyMedium,
                color = pal.pop,
                fontWeight = FontWeight.SemiBold,
            )
            if (recap.biggestDayDate.isNotBlank()) {
                Text(
                    text = "Biggest day: ${recap.biggestDayDate} (${recap.biggestDayMinutes} min)",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.80f),
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    if (recap.deviceMix.isNotEmpty()) {
        Text("WHERE YOU LISTENED", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.78f), letterSpacing = 1.1.sp)
        Spacer(Modifier.height(8.dp))
        val maxDev = recap.deviceMix.maxOfOrNull { it.plays.toLong() }?.coerceAtLeast(1L) ?: 1L
        recap.deviceMix.forEachIndexed { idx, dev ->
            val frac = (dev.plays.toFloat() / maxDev.toFloat()).coerceIn(0.10f, 1f)
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(dev.deviceLabel, style = MaterialTheme.typography.titleSmall, color = Color.White, fontWeight = FontWeight.Bold)
                    Text("${dev.plays} plays · ${dev.listenedMs.toLong() / 60_000L} min", style = MaterialTheme.typography.labelMedium, color = pal.pop)
                }
                Spacer(Modifier.height(3.dp))
                Box(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.14f))) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (idx == 0) pal.pop else pal.secondary),
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(22.dp))
    val ink = if (pal.pop.luminance() > 0.45f) Color.Black else Color.White
    Button(
        onClick = onSharePoster,
        colors = ButtonDefaults.buttonColors(containerColor = pal.pop),
        shape = RoundedCornerShape(999.dp),
        modifier = Modifier.fillMaxWidth().height(50.dp),
    ) {
        Icon(Icons.Rounded.Share, contentDescription = null, tint = ink)
        Spacer(Modifier.width(8.dp))
        Text("Share ${recap.year} Recap Poster (PNG)", color = ink, fontWeight = FontWeight.ExtraBold)
    }
    if (recap.topTracks.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onSavePlaylist,
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth().height(46.dp),
        ) {
            Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = Color.White)
            Spacer(Modifier.width(8.dp))
            Text("Save ${recap.year} Top Songs Playlist", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}
