package dev.livelydesk.ferric.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FlipToBack
import androidx.compose.material.icons.rounded.FlipToFront
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.livelydesk.ferric.R
import dev.livelydesk.ferric.ui.components.ArtworkThumb
import dev.livelydesk.ferric.ui.theme.CoverShadeColors
import dev.livelydesk.ferric.ui.theme.FERRIC_MOTION_MS
import dev.livelydesk.ferric.ui.theme.FerricEaseOut
import dev.livelydesk.ferric.ui.theme.FerricVisualPalette
import dev.livelydesk.ferric.ui.theme.GlassTier
import dev.livelydesk.ferric.ui.theme.LocalBackdropState
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.ferricBackdropSource
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.ui.theme.ferricLiquidGlass
import dev.livelydesk.ferric.ui.theme.rememberFerricBackdropState
import dev.livelydesk.ferric.util.CollageCardVariant
import dev.livelydesk.ferric.util.PosterParticleEffect
import dev.livelydesk.ferric.util.ShareCardAspect
import dev.livelydesk.ferric.util.ShareCardRenderer
import dev.livelydesk.ferric.util.ShareCardStyle
import dev.livelydesk.ferric.util.ShareCollageItem
import dev.livelydesk.ferric.util.SubjectCutoutEffect
import dev.livelydesk.ferric.util.SubjectCutoutHelper
import dev.livelydesk.ferric.util.SubjectCutoutSource
import dev.livelydesk.ferric.util.SubjectDetectionMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.ferric_mobile_ffi.FfiLyricsState
import uniffi.ferric_mobile_ffi.FfiTrack

private enum class PosterToolTab(val label: String) {
    PHOTO("Photo"),
    CARDS("Cards"),
    STYLE("Style"),
    EFFECTS("Effects"),
    SONGS("Songs"),
}

private enum class PosterLayoutPreset(val label: String) {
    CORNERS("Four Corners"),
    ORBIT("Halo Orbit"),
    COVERFLOW("3D CoverFlow"),
    SHOWCASE("Spotlight"),
    DIAGONAL("Cascade"),
    STACKED("Deck Fan"),
    MAGAZINE("Editorial"),
    POLAROID("Scrapbook"),
}

@Composable
fun ShareCollageEditor(
    seedTracks: List<FfiTrack>,
    catalogTracks: List<FfiTrack>,
    defaultCoverUrl: String?,
    coverShade: CoverShadeColors,
    onFetchTrackLyrics: suspend (FfiTrack) -> Result<FfiLyricsState>,
    onSearchOnlineSongs: (String) -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalFerricPalette.current
    val scope = rememberCoroutineScope()

    val seedKey = remember(seedTracks) { seedTracks.take(5).joinToString("|") { it.id } }
    val cardItems = remember(seedKey) {
        mutableStateListOf<ShareCollageItem>().apply {
            val initial = seedTracks.distinctBy { it.id }.take(4)
            addAll(buildInitialCollageLayout(initial, PosterLayoutPreset.CORNERS))
        }
    }
    var activeLayoutPreset by remember(seedKey) {
        mutableStateOf(PosterLayoutPreset.CORNERS)
    }
    var selectedCardId by remember(seedKey) {
        mutableStateOf(cardItems.firstOrNull()?.id)
    }
    var activeToolTab by remember(seedKey) {
        mutableStateOf(if (cardItems.isEmpty()) PosterToolTab.SONGS else PosterToolTab.PHOTO)
    }
    var aspect by remember { mutableStateOf(ShareCardAspect.STORY_9_16) }

    fun reflowCardsToPreset(
        tracks: List<FfiTrack>,
        preset: PosterLayoutPreset,
        targetAspect: ShareCardAspect = aspect,
        focusTrackId: String? = selectedCardId,
    ) {
        val variantMap = cardItems.associate { it.track.id to it.variant }
        val lyricMap = cardItems.associate { it.track.id to it.lyricExcerpt }
        val depthMap = cardItems.associate { it.track.id to it.behindSubject }
        val rearranged = buildInitialCollageLayout(tracks, preset, targetAspect).map { item ->
            item.copy(
                variant = variantMap[item.track.id] ?: item.variant,
                lyricExcerpt = lyricMap[item.track.id] ?: item.lyricExcerpt,
                behindSubject = depthMap[item.track.id] ?: item.behindSubject,
            )
        }
        cardItems.clear()
        cardItems.addAll(rearranged)
        selectedCardId = focusTrackId?.takeIf { id -> rearranged.any { it.id == id } }
            ?: rearranged.lastOrNull()?.id
    }
    var cardStyle by remember { mutableStateOf(ShareCardStyle.LIQUID_GLASS) }
    var customBgUri by remember { mutableStateOf<Uri?>(null) }
    var bgOffsetX by remember { mutableFloatStateOf(0f) }
    var bgOffsetY by remember { mutableFloatStateOf(0f) }
    var bgScale by remember { mutableFloatStateOf(1f) }
    var bgIntrinsicSize by remember { mutableStateOf(Size.Unspecified) }
    var bgDarken by remember { mutableFloatStateOf(0.22f) }
    var bgBlurFraction by remember { mutableFloatStateOf(0f) }
    var subjectCutoutEnabled by remember { mutableStateOf(false) }
    var subjectDetectionMode by remember { mutableStateOf(SubjectDetectionMode.FULL_SUBJECT) }
    var subjectSensitivity by remember { mutableFloatStateOf(0.58f) }
    var particleEffect by remember { mutableStateOf(PosterParticleEffect.STARDUST) }
    var overlayIntensity by remember { mutableFloatStateOf(0.85f) }
    var showWatermark by remember { mutableStateOf(true) }
    var exporting by remember { mutableStateOf(false) }
    var songFilter by remember { mutableStateOf("") }
    var dockExpanded by remember { mutableStateOf(false) }
    var inputFocused by remember { mutableStateOf(false) }
    var draggingCardId by remember { mutableStateOf<String?>(null) }
    var snapGuideX by remember { mutableStateOf(false) }
    var snapGuideY by remember { mutableStateOf(false) }

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    // Per-track lyrics cache for LYRIC_CARD customization inside Poster mode
    val trackLyricsCache = remember { mutableStateMapOf<String, List<String>>() }
    val lyricsLoadingIds = remember { mutableStateMapOf<String, Boolean>() }

    // Foreground subject cutout cached on raw extraction so Sensitivity changes re-matte in <15ms
    // without re-running ML Kit or causing concurrent native segmenter overlap.
    var cutoutEffect by remember { mutableStateOf(SubjectCutoutEffect.NONE) }
    var cachedCroppedForCutout by remember { mutableStateOf<Bitmap?>(null) }
    var cachedRawExtraction by remember { mutableStateOf<SubjectCutoutHelper.RawSubjectExtraction?>(null) }
    var subjectCutoutBmp by remember { mutableStateOf<Bitmap?>(null) }
    var stylizedCutoutBmp by remember { mutableStateOf<Bitmap?>(null) }
    var cutoutSource by remember { mutableStateOf<SubjectCutoutSource?>(null) }
    var cutoutStatusText by remember { mutableStateOf("Detecting subject...") }
    var cutoutTransform by remember { mutableStateOf(Triple(0f, 0f, 1f)) }
    var extractingCutout by remember { mutableStateOf(false) }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            customBgUri = uri
            bgOffsetX = 0f
            bgOffsetY = 0f
            bgScale = 1f
            bgIntrinsicSize = Size.Unspecified
            if (cardStyle == ShareCardStyle.AMOLED) {
                cardStyle = ShareCardStyle.LIQUID_GLASS
            }
        }
    }

    val selectableCatalog = remember(seedTracks, catalogTracks, songFilter) {
        val merged = LinkedHashMap<String, FfiTrack>()
        for (t in seedTracks) merged.putIfAbsent(t.id, t)
        for (t in catalogTracks) merged.putIfAbsent(t.id, t)
        val q = songFilter.trim().lowercase()
        if (q.isEmpty()) {
            merged.values.toList()
        } else {
            merged.values.filter {
                it.title.lowercase().contains(q) || it.artist.lowercase().contains(q)
            }
        }
    }

    val selectedIds = remember(cardItems.size, cardItems.map { it.track.id }) {
        cardItems.map { it.track.id }.toSet()
    }
    val selectedCard = cardItems.find { it.id == selectedCardId } ?: cardItems.lastOrNull()
    var fixedCoverBgUrl by remember(seedKey) {
        mutableStateOf(defaultCoverUrl ?: cardItems.firstOrNull()?.track?.thumbnailUrl)
    }
    val bgModel: Any? = customBgUri ?: fixedCoverBgUrl
    var cutoutFailureNotified by remember(bgModel) { mutableStateOf(false) }

    val effBgOx = if (customBgUri != null) bgOffsetX else 0f
    val effBgOy = if (customBgUri != null) bgOffsetY else 0f
    val effBgScale = if (customBgUri != null) bgScale else 1f

    // Stage 1: Run isolated ML Kit + fallback subject segmentation only when photo, aspect, mode, or crop changes.
    LaunchedEffect(
        bgModel,
        aspect,
        subjectCutoutEnabled,
        subjectDetectionMode,
        effBgOx,
        effBgOy,
        effBgScale,
    ) {
        if (!subjectCutoutEnabled || bgModel == null) {
            cachedCroppedForCutout = null
            cachedRawExtraction = null
            subjectCutoutBmp = null
            cutoutSource = null
            extractingCutout = false
            return@LaunchedEffect
        }
        if (customBgUri != null && (abs(effBgOx) > 0.001f || abs(effBgOy) > 0.001f || effBgScale > 1.005f)) {
            delay(180L)
        }
        extractingCutout = true
        cutoutStatusText = "Detecting subject..."
        val fetched = try {
            val rawPhoto = ShareCardRenderer.fetchBitmap(context, bgModel, maxSize = 1080)
            if (rawPhoto != null && !rawPhoto.isRecycled) {
                val targetW = 720
                val targetH = if (aspect == ShareCardAspect.STORY_9_16) 1280 else 720
                val cropped = SubjectCutoutHelper.cropCenterToTarget(
                    src = rawPhoto,
                    targetW = targetW,
                    targetH = targetH,
                    offsetX = effBgOx,
                    offsetY = effBgOy,
                    bgScale = effBgScale,
                )
                val rawMask = SubjectCutoutHelper.extractRawSubjectMask(
                    context = context,
                    croppedBackdrop = cropped,
                    mode = subjectDetectionMode,
                    onStatus = { msg -> mainHandler.post { cutoutStatusText = msg } },
                )
                if (rawMask != null) cropped to rawMask else null
            } else {
                null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (fetched == null && !cutoutFailureNotified) {
            cutoutFailureNotified = true
            onMessage("No clear subject detected — try Full Subject or raise Sensitivity")
        }
        cachedCroppedForCutout = fetched?.first
        cachedRawExtraction = fetched?.second
        cutoutSource = fetched?.second?.rawMask?.source
        cutoutTransform = Triple(effBgOx, effBgOy, effBgScale)
        extractingCutout = false
    }

    // Stage 2: Pure-CPU matte refinement runs instantaneously whenever Subject Sensitivity adjusts.
    LaunchedEffect(cachedCroppedForCutout, cachedRawExtraction, subjectSensitivity) {
        val cropped = cachedCroppedForCutout
        val raw = cachedRawExtraction
        if (cropped == null || cropped.isRecycled || raw == null) {
            subjectCutoutBmp = null
            return@LaunchedEffect
        }
        val rendered = withContext(Dispatchers.Default) {
            runCatching {
                SubjectCutoutHelper.renderMatteFromRaw(
                    croppedBackdrop = cropped,
                    raw = raw,
                    darkenFraction = 0f,
                    sensitivity = subjectSensitivity,
                )
            }.getOrNull()
        }
        subjectCutoutBmp = rendered?.bitmap
        if (rendered != null) {
            cutoutSource = rendered.source
        }
    }

    LaunchedEffect(subjectCutoutBmp, cutoutEffect, coverShade.accent) {
        val baseBmp = subjectCutoutBmp
        if (baseBmp == null || baseBmp.isRecycled || cutoutEffect == SubjectCutoutEffect.NONE) {
            stylizedCutoutBmp = null
            return@LaunchedEffect
        }
        val accentArgb = coverShade.accent.toArgb()
        val styled = try {
            withContext(Dispatchers.Default) {
                SubjectCutoutHelper.applyCutoutEffect(baseBmp, cutoutEffect, accentArgb)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        stylizedCutoutBmp = styled
    }

    DisposableEffect(Unit) {
        onDispose {
            stylizedCutoutBmp = null
            subjectCutoutBmp = null
            cachedRawExtraction = null
            cachedCroppedForCutout = null
        }
    }

    // Fetch real lyrics when a card switches to Lyrics variant or is selected in Cards tab.
    LaunchedEffect(selectedCard?.track?.id, selectedCard?.variant) {
        val card = selectedCard ?: return@LaunchedEffect
        if (card.variant != CollageCardVariant.LYRIC_CARD) return@LaunchedEffect
        val track = card.track
        if (trackLyricsCache.containsKey(track.id) || lyricsLoadingIds[track.id] == true) return@LaunchedEffect
        lyricsLoadingIds[track.id] = true
        val res = onFetchTrackLyrics(track)
        lyricsLoadingIds[track.id] = false
        val lines = res.getOrNull()?.lines?.map { it.text.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        trackLyricsCache[track.id] = lines
    }

    val cardBackdrop = rememberFerricBackdropState()
    val usesOpticalGlass = cardStyle == ShareCardStyle.LIQUID_GLASS || cardStyle == ShareCardStyle.FROSTED
    dev.livelydesk.ferric.ui.theme.LegacyStaticBackdropBlurEffect(
        backdrop = cardBackdrop,
        enabled = usesOpticalGlass,
        debounceMs = 90L,
        blurRadius = if (cardStyle == ShareCardStyle.FROSTED) 14 else 9,
        saturation = if (cardStyle == ShareCardStyle.FROSTED) 1.28f else 1.38f,
    )
    val liquidPreviewPalette = remember(coverShade, palette.fontFamilyName, palette.editorialMode) {
        FerricVisualPalette(
            isLight = false,
            isLiquidGlass = true,
            glassOpacity = 0.68f,
            glassTint = coverShade.glassTint,
            accent = coverShade.accent,
            cornerRadiusDp = 20.dp,
            editorialMode = palette.editorialMode,
            fontFamilyName = palette.fontFamilyName,
        )
    }
    val outerCorner = (palette.cornerRadiusDp.value * 0.9f).coerceIn(14f, 24f).dp

    val isExpandedEditor = isImeVisible || inputFocused || dockExpanded

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    val responsiveDockHeight = (maxHeight * 0.41f).coerceIn(258.dp, 344.dp)
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!isExpandedEditor) {
            // Spacious Full-Height Interactive Multi-Card Poster Stage
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                val canvasAspect = if (aspect == ShareCardAspect.STORY_9_16) 9f / 16f else 1f
                val stageW = minOf(maxWidth, maxHeight * canvasAspect)
                val stageH = stageW / canvasAspect

                Box(
                    modifier = Modifier
                        .size(stageW, stageH)
                        .animateContentSize(animationSpec = tween(FERRIC_MOTION_MS, easing = FerricEaseOut))
                        .clip(RoundedCornerShape(outerCorner)),
                ) {
                    val canvasWidthPx = with(density) { stageW.toPx() }.coerceAtLeast(1f)
                    val canvasHeightPx = with(density) { stageH.toPx() }.coerceAtLeast(1f)

                    LaunchedEffect(bgScale, bgIntrinsicSize, aspect, customBgUri) {
                        if (customBgUri != null) {
                            val (cx, cy) = clampBackdropOffsets(
                                offsetX = bgOffsetX,
                                offsetY = bgOffsetY,
                                scale = bgScale,
                                stageW = canvasWidthPx,
                                stageH = canvasHeightPx,
                                intrinsicSize = bgIntrinsicSize,
                            )
                            bgOffsetX = cx
                            bgOffsetY = cy
                        }
                    }

                    // Layer 1: Backdrop Photo (Darken & Blur) captured into cardBackdrop
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .ferricBackdropSource(cardBackdrop)
                            .backdropPanZoomGesture(
                                enabled = customBgUri != null && cardStyle != ShareCardStyle.AMOLED,
                                stageWidthPx = canvasWidthPx,
                                stageHeightPx = canvasHeightPx,
                                intrinsicSize = bgIntrinsicSize,
                                scale = bgScale,
                                offsetX = bgOffsetX,
                                offsetY = bgOffsetY,
                            ) { nx, ny, ns ->
                                bgOffsetX = nx
                                bgOffsetY = ny
                                bgScale = ns
                            },
                    ) {
                        val blurModifier = if (bgBlurFraction > 0.02f && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                            Modifier.blur((bgBlurFraction * 18f).dp)
                        } else {
                            Modifier
                        }
                        if (cardStyle == ShareCardStyle.AMOLED && customBgUri == null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.radialGradient(
                                            colors = listOf(
                                                coverShade.accent.copy(alpha = 0.62f),
                                                coverShade.orb1.copy(alpha = 0.78f),
                                                Color(0xFF0A0D16),
                                            ),
                                        ),
                                    ),
                            )
                            if (bgModel != null) {
                                SharePannableBackdrop(
                                    model = bgModel,
                                    offsetX = effBgOx,
                                    offsetY = effBgOy,
                                    scale = effBgScale,
                                    blurFraction = bgBlurFraction,
                                    modifier = blurModifier,
                                    onIntrinsicSizeKnown = {
                                        if (customBgUri != null) {
                                            bgIntrinsicSize = it
                                        }
                                    },
                                )
                            }
                            if (bgDarken > 0.01f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = bgDarken.coerceIn(0f, 0.85f))),
                                )
                            }
                        }
                    }

                    // Layer 2 + Foreground Subject Cutout + Layer 3 Cards
                    val stageScope = this
                    val cutout = subjectCutoutBmp
                    val hasActiveCutout = subjectCutoutEnabled && cutout != null
                    val behindCards = if (hasActiveCutout) cardItems.filter { it.behindSubject } else emptyList()
                    val frontCards = if (hasActiveCutout) cardItems.filter { !it.behindSubject } else cardItems.toList()

                    @Composable
                    fun RenderInteractiveCard(item: ShareCollageItem, visualIdx: Int) {
                        val fracW: Float
                        val fracH: Float
                        val baseCornerRatio: Float
                        when (item.variant) {
                            CollageCardVariant.WIDGET_PLAYER -> {
                                fracW = 455f / 1080f
                                fracH = 680f / aspect.heightPx.toFloat()
                                baseCornerRatio = 52f / 455f
                            }
                            CollageCardVariant.LYRIC_CARD -> {
                                fracW = 560f / 1080f
                                fracH = 590f / aspect.heightPx.toFloat()
                                baseCornerRatio = 52f / 560f
                            }
                            CollageCardVariant.VINYL_DISC -> {
                                fracW = 620f / 1080f
                                fracH = 440f / aspect.heightPx.toFloat()
                                baseCornerRatio = 48f / 620f
                            }
                            CollageCardVariant.MINI_PILL -> {
                                fracW = 600f / 1080f
                                fracH = 162f / aspect.heightPx.toFloat()
                                baseCornerRatio = 81f / 600f
                            }
                        }
                        val cardW = stageW * fracW
                        val cardH = stageH * fracH
                        val cornerDp = cardW * baseCornerRatio
                        val isSelected = selectedCard?.id == item.id
                        val currentItemState by rememberUpdatedState(item)
                        val tiltY = currentItemState.tiltYDeg.coerceIn(-36f, 36f)
                        val tiltX = currentItemState.tiltXDeg.coerceIn(-30f, 30f)
                        val tiltMag = kotlin.math.hypot(tiltX.toDouble(), tiltY.toDouble()).toFloat()

                        Box(
                            modifier = with(stageScope) {
                                Modifier.align(Alignment.Center)
                            }
                                .size(cardW, cardH)
                                .offset {
                                    IntOffset(
                                        x = (currentItemState.offsetXNorm * canvasWidthPx).roundToInt(),
                                        y = (currentItemState.offsetYNorm * canvasHeightPx).roundToInt(),
                                    )
                                }
                                .graphicsLayer {
                                    cameraDistance = (canvasWidthPx * ShareCardRenderer.SHARE_3D_CAMERA_RATIO).coerceAtLeast(16f)
                                    scaleX = currentItemState.scale
                                    scaleY = currentItemState.scale
                                    rotationZ = currentItemState.rotationDeg
                                    rotationY = tiltY
                                    rotationX = tiltX
                                }
                                .pointerInput(item.id) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        selectedCardId = item.id
                                        val bringIdx = cardItems.indexOfFirst { it.id == item.id }
                                        if (bringIdx in 0 until cardItems.lastIndex) {
                                            val moved = cardItems.removeAt(bringIdx)
                                            cardItems.add(moved)
                                        }
                                        val initialSnap = cardItems.find { it.id == item.id }
                                        var rawX = initialSnap?.offsetXNorm ?: 0f
                                        var rawY = initialSnap?.offsetYNorm ?: 0f
                                        var rawRot = initialSnap?.rotationDeg ?: 0f
                                        var wasSnappedX = false
                                        var wasSnappedY = false
                                        var pastTouchSlop = false
                                        val touchSlop = viewConfiguration.touchSlop
                                        var zoomAccum = 1f
                                        var rotAccum = 0f
                                        var panAccum = Offset.Zero

                                        try {
                                            do {
                                                val event = awaitPointerEvent()
                                                val canceled = event.changes.any { it.isConsumed }
                                                if (!canceled) {
                                                    val zoomChange = event.calculateZoom()
                                                    val rotationChange = event.calculateRotation()
                                                    val panChange = event.calculatePan()

                                                    if (!pastTouchSlop) {
                                                        zoomAccum *= zoomChange
                                                        rotAccum += rotationChange
                                                        panAccum += panChange
                                                        val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                                        val zoomMotion = abs(1f - zoomAccum) * centroidSize
                                                        val rotMotion = abs(rotAccum * PI.toFloat() * centroidSize / 180f)
                                                        val panMotion = panAccum.getDistance()
                                                        if (zoomMotion > touchSlop || rotMotion > touchSlop || panMotion > touchSlop) {
                                                            pastTouchSlop = true
                                                            draggingCardId = item.id
                                                        }
                                                    }
                                                    if (pastTouchSlop) {
                                                        val pos = cardItems.indexOfFirst { it.id == item.id }
                                                        if (pos >= 0) {
                                                            val cur = cardItems[pos]
                                                            rawX = (rawX + panChange.x / canvasWidthPx).coerceIn(-0.46f, 0.46f)
                                                            rawY = (rawY + panChange.y / canvasHeightPx).coerceIn(-0.46f, 0.46f)
                                                            rawRot = (rawRot + rotationChange).coerceIn(-60f, 60f)

                                                            val isSnappedX = abs(rawX) < 0.018f
                                                            val isSnappedY = abs(rawY) < 0.016f
                                                            if ((isSnappedX && !wasSnappedX) || (isSnappedY && !wasSnappedY)) {
                                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            }
                                                            wasSnappedX = isSnappedX
                                                            wasSnappedY = isSnappedY
                                                            snapGuideX = isSnappedX
                                                            snapGuideY = isSnappedY

                                                            val appliedX = if (isSnappedX) 0f else rawX
                                                            val appliedY = if (isSnappedY) 0f else rawY
                                                            val appliedRot = if (abs(rawRot) < 3.2f) 0f else rawRot
                                                            cardItems[pos] = cur.copy(
                                                                offsetXNorm = appliedX,
                                                                offsetYNorm = appliedY,
                                                                scale = (cur.scale * zoomChange).coerceIn(0.42f, 1.45f),
                                                                rotationDeg = appliedRot,
                                                            )
                                                        }
                                                        event.changes.forEach { ch ->
                                                            if (ch.positionChanged()) ch.consume()
                                                        }
                                                    }
                                                }
                                            } while (event.changes.any { it.pressed })
                                        } finally {
                                            draggingCardId = null
                                            snapGuideX = false
                                            snapGuideY = false
                                        }
                                    }
                                },
                        ) {
                            // Subtle sculptural 3D crystal edge thickness rim (vanishes cleanly when tilt is 0°)
                            if (tiltMag >= 1.5f) {
                                val edgeScale = (tiltMag / 26f).coerceIn(0f, 1f)
                                val rimDx = ((-tiltY / 28f).coerceIn(-1f, 1f) * (4.2f * edgeScale)).dp
                                val rimDy = ((tiltX / 24f).coerceIn(-1f, 1f) * (4.2f * edgeScale)).dp
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .offset(x = rimDx, y = rimDy)
                                        .clip(RoundedCornerShape(cornerDp))
                                        .background(Color(0xFF0A0E18).copy(alpha = 0.28f * edgeScale))
                                        .border(
                                            1.1.dp,
                                            Color(0xFFE4F0FF).copy(alpha = 0.42f * edgeScale),
                                            RoundedCornerShape(cornerDp),
                                        ),
                                )
                            }
                            val posterTransformKey =
                                currentItemState.scale.toBits().toLong() xor
                                    (currentItemState.rotationDeg.toBits().toLong() shl 9) xor
                                    (tiltX.toBits().toLong() shl 18) xor
                                    (tiltY.toBits().toLong() shl 27) xor
                                    (currentItemState.offsetXNorm.toBits().toLong() shl 36) xor
                                    (currentItemState.offsetYNorm.toBits().toLong() shl 45)
                            val surfaceMod = when (cardStyle) {
                                ShareCardStyle.LIQUID_GLASS -> Modifier
                                    .fillMaxSize()
                                    .shadow(
                                        elevation = 18.dp,
                                        shape = RoundedCornerShape(cornerDp),
                                        ambientColor = Color.Black.copy(alpha = 0.56f),
                                        spotColor = Color.Black.copy(alpha = 0.68f),
                                    )
                                    .ferricLiquidGlass(
                                        cornerRadius = cornerDp,
                                        blurRadius = 3.dp,
                                        refractionHeight = 28.dp,
                                        refractionAmount = 32.dp,
                                        chromaticDispersion = 1.28f,
                                        saturation = 1.78f,
                                        anchorAlphaOverride = 0.045f,
                                        alwaysGlass = true,
                                        tier = GlassTier.HERO_LENS,
                                        sharpDiagonals = false,
                                        compensateParentTransform = true,
                                        transformKey = posterTransformKey,
                                        iosGlassOptics = true,
                                    )
                                ShareCardStyle.FROSTED -> Modifier
                                    .fillMaxSize()
                                    .shadow(
                                        elevation = 15.dp,
                                        shape = RoundedCornerShape(cornerDp),
                                        ambientColor = Color.Black.copy(alpha = 0.48f),
                                        spotColor = Color.Black.copy(alpha = 0.58f),
                                    )
                                    .ferricLiquidGlass(
                                        cornerRadius = cornerDp,
                                        blurRadius = 15.dp,
                                        refractionHeight = 10.dp,
                                        refractionAmount = 8.dp,
                                        chromaticDispersion = 0.25f,
                                        saturation = 1.32f,
                                        veilScale = 0.56f,
                                        alwaysGlass = true,
                                        tier = GlassTier.HERO_LENS,
                                        sharpDiagonals = false,
                                        compensateParentTransform = true,
                                        transformKey = posterTransformKey,
                                    )
                                ShareCardStyle.AMOLED -> Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(cornerDp))
                                    .background(Color(0xF60D0E12))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(cornerDp))
                                ShareCardStyle.ADAPTIVE_GRADIENT -> Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(cornerDp))
                                    .background(Color(0xB8121622))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(cornerDp))
                            }
                            Box(
                                modifier = surfaceMod.then(
                                    if (isSelected && activeToolTab == PosterToolTab.CARDS) {
                                        Modifier.border(1.5.dp, palette.accent.copy(alpha = 0.92f), RoundedCornerShape(cornerDp))
                                    } else {
                                        Modifier
                                    },
                                ),
                            ) {
                                PosterCardContentPreview(item = item)
                                if (tiltMag >= 1.2f) {
                                    val glareIntensity = (tiltMag / 26f).coerceIn(0.18f, 1f)
                                    val shiftFrac = (0.5f + tiltY / 56f - tiltX / 64f).coerceIn(0.14f, 0.86f)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(cornerDp))
                                            .background(
                                                Brush.linearGradient(
                                                    colorStops = arrayOf(
                                                        (shiftFrac - 0.34f).coerceIn(0f, 0.88f) to Color.Transparent,
                                                        shiftFrac to Color.White.copy(alpha = 0.28f * glareIntensity),
                                                        (shiftFrac + 0.34f).coerceIn(0.12f, 1f) to Color.Transparent,
                                                    ),
                                                ),
                                            ),
                                    )
                                }
                            }
                        }
                    }

                    CompositionLocalProvider(
                        LocalBackdropState provides cardBackdrop,
                        LocalFerricPalette provides (if (usesOpticalGlass) liquidPreviewPalette else palette),
                    ) {
                        behindCards.forEachIndexed { idx, item ->
                            androidx.compose.runtime.key(item.id) {
                                RenderInteractiveCard(item, idx)
                            }
                        }
                        if (subjectCutoutEnabled && cutout != null) {
                            val dimScale = (1f - bgDarken.coerceIn(0f, 0.85f) * 0.40f).coerceIn(0.45f, 1f)
                            val dimFilter = remember(dimScale) {
                                ColorFilter.colorMatrix(
                                    ColorMatrix(
                                        floatArrayOf(
                                            dimScale, 0f, 0f, 0f, 0f,
                                            0f, dimScale, 0f, 0f, 0f,
                                            0f, 0f, dimScale, 0f, 0f,
                                            0f, 0f, 0f, 1f, 0f,
                                        ),
                                    ),
                                )
                            }
                            val (cutOx, cutOy, cutScale) = cutoutTransform
                            val relScale = effBgScale / cutScale.coerceAtLeast(1f)
                            val displayCutout = stylizedCutoutBmp ?: cutout
                            val displayCutoutImg = remember(displayCutout) { displayCutout.asImageBitmap() }
                            Image(
                                bitmap = displayCutoutImg,
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                colorFilter = dimFilter,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        translationX = (effBgOx - relScale * cutOx) * canvasWidthPx
                                        translationY = (effBgOy - relScale * cutOy) * canvasHeightPx
                                        scaleX = relScale
                                        scaleY = relScale
                                    },
                            )
                        }
                        frontCards.forEachIndexed { idx, item ->
                            androidx.compose.runtime.key(item.id) {
                                RenderInteractiveCard(item, behindCards.size + idx)
                            }
                        }
                    }

                    if (draggingCardId != null && (snapGuideX || snapGuideY)) {
                        val guideColor = palette.accent.copy(alpha = 0.78f)
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            if (snapGuideX) {
                                drawLine(
                                    color = guideColor,
                                    start = Offset(size.width * 0.5f, 0f),
                                    end = Offset(size.width * 0.5f, size.height),
                                    strokeWidth = 1.5f,
                                )
                            }
                            if (snapGuideY) {
                                drawLine(
                                    color = guideColor,
                                    start = Offset(0f, size.height * 0.5f),
                                    end = Offset(size.width, size.height * 0.5f),
                                    strokeWidth = 1.5f,
                                )
                            }
                        }
                    }

                    if (extractingCutout && subjectCutoutEnabled) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 8.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.Black.copy(alpha = 0.64f))
                                .border(0.8.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 11.dp, vertical = 4.5.dp),
                        ) {
                            Text(
                                text = cutoutStatusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }
                    }

                    if (cardItems.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .clickable { activeToolTab = PosterToolTab.SONGS }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        ) {
                            Text(
                                text = "Tap Songs below to pick 1–5 tracks",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                        }
                    }

                    if (particleEffect != PosterParticleEffect.NONE) {
                        val accentArgb = coverShade.accent.toArgb()
                        val cornersSnapshot = cardItems.map { item ->
                            val fracW: Float
                            val fracH: Float
                            when (item.variant) {
                                CollageCardVariant.WIDGET_PLAYER -> {
                                    fracW = 455f / 1080f
                                    fracH = 680f / aspect.heightPx.toFloat()
                                }
                                CollageCardVariant.LYRIC_CARD -> {
                                    fracW = 560f / 1080f
                                    fracH = 590f / aspect.heightPx.toFloat()
                                }
                                CollageCardVariant.VINYL_DISC -> {
                                    fracW = 620f / 1080f
                                    fracH = 440f / aspect.heightPx.toFloat()
                                }
                                CollageCardVariant.MINI_PILL -> {
                                    fracW = 600f / 1080f
                                    fracH = 162f / aspect.heightPx.toFloat()
                                }
                            }
                            val cx = canvasWidthPx * (0.5f + item.offsetXNorm)
                            val cy = canvasHeightPx * (0.5f + item.offsetYNorm)
                            val lx = canvasWidthPx * fracW * 0.48f * item.scale
                            val ly = -canvasHeightPx * fracH * 0.48f * item.scale
                            val rad = (item.rotationDeg * PI / 180.0)
                            val cosA = cos(rad).toFloat()
                            val sinA = sin(rad).toFloat()
                            (cx + lx * cosA - ly * sinA) to (cy + lx * sinA + ly * cosA)
                        }
                        val metaLabel = (selectedCard?.track?.artist ?: cardItems.firstOrNull()?.track?.artist)
                            ?.trim()
                            ?.uppercase()
                            ?.ifBlank { "FERRIC ARCHIVE" }
                            ?: "FERRIC ARCHIVE"
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawIntoCanvas { drawCanvas ->
                                ShareCardRenderer.drawPosterParticleEffects(
                                    canvas = drawCanvas.nativeCanvas,
                                    w = size.width,
                                    h = size.height,
                                    cardRimCorners = cornersSnapshot,
                                    effect = particleEffect,
                                    accentArgb = accentArgb,
                                    intensity = overlayIntensity,
                                    metaLabel = metaLabel,
                                )
                            }
                        }
                    }

                    if (showWatermark) {
                        OutsideWatermarkOverlay(
                            aspect = aspect,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }

        val allowUnboundedLazyColumn = isExpandedEditor && (
            activeToolTab == PosterToolTab.SONGS ||
                (activeToolTab == PosterToolTab.CARDS && selectedCard?.variant == CollageCardVariant.LYRIC_CARD)
            )

        // Responsive Liquid Glass Studio Dock Panel
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isExpandedEditor) Modifier.weight(1f) else Modifier.height(responsiveDockHeight))
                .animateContentSize(animationSpec = tween(220, easing = FerricEaseOut))
                .ferricLiquidGlass(
                    cornerRadius = 22.dp,
                    blurRadius = 14.dp,
                    refractionHeight = 14.dp,
                    refractionAmount = 10.dp,
                    chromaticDispersion = 0.42f,
                    saturation = 1.36f,
                    veilScale = 0.50f,
                    alwaysGlass = true,
                    tier = GlassTier.HERO_LENS,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(PosterToolTab.entries, key = { it.name }) { tab ->
                        val badge = if (tab == PosterToolTab.SONGS) " (${cardItems.size}/5)" else ""
                        PosterChip(
                            label = "${tab.label}$badge",
                            selected = activeToolTab == tab,
                            onClick = {
                                if (activeToolTab != tab) {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    inputFocused = false
                                    dockExpanded = false
                                }
                                activeToolTab = tab
                            },
                        )
                    }
                }
                if (isExpandedEditor || activeToolTab == PosterToolTab.SONGS ||
                    (activeToolTab == PosterToolTab.CARDS && selectedCard?.variant == CollageCardVariant.LYRIC_CARD)
                ) {
                    PosterActionPill(
                        label = when {
                            isImeVisible || inputFocused -> "Done"
                            dockExpanded -> "Show Poster"
                            else -> "Expand"
                        },
                        selected = isExpandedEditor,
                        icon = when {
                            isImeVisible || inputFocused -> Icons.Rounded.KeyboardHide
                            dockExpanded -> Icons.Rounded.ExpandMore
                            else -> Icons.Rounded.ExpandLess
                        },
                        onClick = {
                            if (isImeVisible || inputFocused) {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                inputFocused = false
                                dockExpanded = false
                            } else {
                                dockExpanded = !dockExpanded
                            }
                        },
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .let { base -> if (allowUnboundedLazyColumn) base else base.verticalScroll(rememberScrollState()) },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AnimatedContent(
                    targetState = activeToolTab,
                    modifier = if (allowUnboundedLazyColumn) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                    transitionSpec = {
                        val forward = targetState.ordinal >= initialState.ordinal
                        (fadeIn(tween(200, easing = FerricEaseOut)) +
                            slideInHorizontally(tween(220, easing = FerricEaseOut)) { w -> if (forward) w / 8 else -w / 8 })
                            .togetherWith(
                                fadeOut(tween(140, easing = FerricEaseOut)) +
                                    slideOutHorizontally(tween(180, easing = FerricEaseOut)) { w -> if (forward) -w / 10 else w / 10 },
                            )
                    },
                    label = "posterToolTabSwap",
                ) { currentTab ->
                    Column(
                        modifier = if (allowUnboundedLazyColumn) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (currentTab) {
                            PosterToolTab.PHOTO -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    PosterActionPill(
                                        label = if (customBgUri != null) "Change Photo" else "Choose Photo",
                                        selected = customBgUri != null,
                                        icon = Icons.Rounded.PhotoLibrary,
                                        onClick = {
                                            galleryPicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                            )
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    val cardCover = selectedCard?.track?.thumbnailUrl
                                    if (cardCover != null || customBgUri != null) {
                                        val targetCover = cardCover ?: defaultCoverUrl
                                        PosterActionPill(
                                            label = if (customBgUri != null) "Use Cover" else "Use Card Cover",
                                            selected = false,
                                            icon = Icons.Rounded.Image,
                                            onClick = {
                                                customBgUri = null
                                                if (!targetCover.isNullOrBlank()) {
                                                    fixedCoverBgUrl = targetCover
                                                }
                                                bgOffsetX = 0f
                                                bgOffsetY = 0f
                                                bgScale = 1f
                                                bgIntrinsicSize = Size.Unspecified
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                if (!defaultCoverUrl.isNullOrBlank() && (customBgUri != null || fixedCoverBgUrl != defaultCoverUrl)) {
                                    PosterChip(
                                        label = "Reset to Playlist/Default Cover",
                                        selected = false,
                                        onClick = {
                                            customBgUri = null
                                            fixedCoverBgUrl = defaultCoverUrl
                                            bgOffsetX = 0f
                                            bgOffsetY = 0f
                                            bgScale = 1f
                                            bgIntrinsicSize = Size.Unspecified
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (customBgUri != null) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Drag background or pinch to position photo",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.textSecondary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (abs(bgOffsetX) > 0.002f || abs(bgOffsetY) > 0.002f || bgScale > 1.01f) {
                                            PosterChip(
                                                label = "Center",
                                                selected = false,
                                                onClick = {
                                                    bgOffsetX = 0f
                                                    bgOffsetY = 0f
                                                    bgScale = 1f
                                                },
                                            )
                                        }
                                    }
                                    BackdropSliderRow(
                                        label = "Photo Zoom",
                                        percentText = "${(bgScale * 100f).roundToInt()}%",
                                        value = bgScale,
                                        valueRange = 1f..2.6f,
                                        onValueChange = { bgScale = it },
                                    )
                                }
                                BackdropSliderRow(
                                    label = "Darken",
                                    percentText = "${(bgDarken / 0.85f * 100f).roundToInt()}%",
                                    value = bgDarken,
                                    valueRange = 0f..0.85f,
                                    onValueChange = { bgDarken = it },
                                )
                                BackdropSliderRow(
                                    label = "Blur",
                                    percentText = "${(bgBlurFraction * 100f).roundToInt()}%",
                                    value = bgBlurFraction,
                                    valueRange = 0f..1f,
                                    onValueChange = { bgBlurFraction = it },
                                )
                            }

                            PosterToolTab.CARDS -> {
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(PosterLayoutPreset.entries, key = { it.name }) { preset ->
                                        PosterChip(
                                            label = preset.label,
                                            selected = activeLayoutPreset == preset,
                                            onClick = {
                                                activeLayoutPreset = preset
                                                reflowCardsToPreset(
                                                    tracks = cardItems.map { it.track },
                                                    preset = preset,
                                                )
                                            },
                                        )
                                    }
                                }

                                if (selectedCard == null) {
                                    Text(
                                        text = "Add a song first, then drag/pinch/twist any card directly on the canvas.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textSecondary,
                                    )
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Selected: ${selectedCard.track.title}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        val cardCover = selectedCard.track.thumbnailUrl
                                        if (!cardCover.isNullOrBlank()) {
                                            val isCurrentCoverBg = customBgUri == null && fixedCoverBgUrl == cardCover
                                            PosterActionPill(
                                                label = if (isCurrentCoverBg) "BG Cover" else "Use as BG",
                                                selected = isCurrentCoverBg,
                                                icon = Icons.Rounded.Image,
                                                onClick = {
                                                    customBgUri = null
                                                    fixedCoverBgUrl = cardCover
                                                    bgOffsetX = 0f
                                                    bgOffsetY = 0f
                                                    bgScale = 1f
                                                    bgIntrinsicSize = Size.Unspecified
                                                },
                                            )
                                        }
                                        if (subjectCutoutBmp != null && subjectCutoutEnabled) {
                                            PosterActionPill(
                                                label = if (selectedCard.behindSubject) "Behind Subject" else "In Front",
                                                selected = selectedCard.behindSubject,
                                                icon = if (selectedCard.behindSubject) Icons.Rounded.FlipToBack else Icons.Rounded.FlipToFront,
                                                onClick = {
                                                    val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                    if (idx >= 0) {
                                                        cardItems[idx] = cardItems[idx].copy(behindSubject = !selectedCard.behindSubject)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                    if (!isImeVisible && !inputFocused) {
                                        LazyRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            items(CollageCardVariant.entries, key = { it.name }) { variant ->
                                                PosterChip(
                                                    label = variant.label,
                                                    selected = selectedCard.variant == variant,
                                                    onClick = {
                                                        val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                        if (idx >= 0) {
                                                            cardItems[idx] = cardItems[idx].copy(variant = variant)
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }

                                    // Per-card Lyric Picker when Lyrics variant is chosen
                                    if (selectedCard.variant == CollageCardVariant.LYRIC_CARD) {
                                        val track = selectedCard.track
                                        val loadedLines = trackLyricsCache[track.id]
                                        val isLoadingTrackLyrics = lyricsLoadingIds[track.id] == true
                                        val chosenLines = remember(selectedCard.id, selectedCard.lyricExcerpt) {
                                            selectedCard.lyricExcerpt.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                                        }

                                        OutlinedTextField(
                                            value = selectedCard.lyricExcerpt,
                                            onValueChange = { updated ->
                                                val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                if (idx >= 0) {
                                                    cardItems[idx] = cardItems[idx].copy(lyricExcerpt = updated)
                                                }
                                            },
                                            label = { Text("Card lyric / quote (or tap lines below)") },
                                            minLines = 1,
                                            maxLines = 3,
                                            trailingIcon = {
                                                if (selectedCard.lyricExcerpt.isNotEmpty()) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Close,
                                                        contentDescription = "Clear lyric text",
                                                        modifier = Modifier
                                                            .size(18.dp)
                                                            .clickable {
                                                                val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                                if (idx >= 0) cardItems[idx] = cardItems[idx].copy(lyricExcerpt = "")
                                                            },
                                                    )
                                                }
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .onFocusChanged { inputFocused = it.isFocused },
                                        )

                                        when {
                                            isLoadingTrackLyrics -> {
                                                Text(
                                                    text = "Loading lyrics for ${track.title}...",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.accent,
                                                )
                                            }
                                            loadedLines.isNullOrEmpty() -> {
                                                Text(
                                                    text = "No lyrics found automatically — type a custom quote above.",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.textSecondary,
                                                )
                                            }
                                            else -> {
                                                Text(
                                                    text = "Tap up to 4 lines for this card (${chosenLines.size}/4):",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.textSecondary,
                                                )
                                                LazyColumn(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .then(if (allowUnboundedLazyColumn) Modifier.weight(1f) else Modifier.height(152.dp)),
                                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                                ) {
                                                    itemsIndexed(loadedLines, key = { i, _ -> "pl_${track.id}_$i" }) { _, line ->
                                                        val active = line in chosenLines
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .ferricGlassSurface(
                                                                    palette = palette,
                                                                    cornerRadius = 9.dp,
                                                                    accentGlow = if (active) palette.accent else Color.Unspecified,
                                                                    fallbackColor = if (active) palette.accent.copy(alpha = 0.22f) else palette.elevated,
                                                                )
                                                                .clickable {
                                                                    val nextList = chosenLines.toMutableList()
                                                                    if (active) {
                                                                        nextList.remove(line)
                                                                    } else if (nextList.size < 4) {
                                                                        nextList.add(line)
                                                                    } else {
                                                                        onMessage("Maximum 4 lyric lines per poster card")
                                                                    }
                                                                    val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                                    if (idx >= 0) {
                                                                        cardItems[idx] = cardItems[idx].copy(
                                                                            lyricExcerpt = nextList.joinToString("\n"),
                                                                        )
                                                                    }
                                                                },
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                            ) {
                                                                Text(
                                                                    text = line,
                                                                    style = MaterialTheme.typography.bodySmall,
                                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                                    color = palette.textPrimary,
                                                                    modifier = Modifier.weight(1f),
                                                                )
                                                                if (active) {
                                                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (!isImeVisible && !inputFocused) {
                                        BackdropSliderRow(
                                            label = "Size",
                                            percentText = "${(selectedCard.scale * 100f).roundToInt()}%",
                                            value = selectedCard.scale,
                                            valueRange = 0.42f..1.45f,
                                            onValueChange = { newScale ->
                                                val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                if (idx >= 0) cardItems[idx] = cardItems[idx].copy(scale = newScale)
                                            },
                                        )
                                        BackdropSliderRow(
                                            label = "3D Tilt Horizontal",
                                            percentText = "${selectedCard.tiltYDeg.roundToInt()}°",
                                            value = selectedCard.tiltYDeg,
                                            valueRange = -32f..32f,
                                            onValueChange = { newTiltY ->
                                                val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                if (idx >= 0) cardItems[idx] = cardItems[idx].copy(tiltYDeg = newTiltY)
                                            },
                                        )
                                        BackdropSliderRow(
                                            label = "3D Tilt Vertical",
                                            percentText = "${selectedCard.tiltXDeg.roundToInt()}°",
                                            value = selectedCard.tiltXDeg,
                                            valueRange = -28f..28f,
                                            onValueChange = { newTiltX ->
                                                val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                if (idx >= 0) cardItems[idx] = cardItems[idx].copy(tiltXDeg = newTiltX)
                                            },
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Box(modifier = Modifier.weight(1f)) {
                                                BackdropSliderRow(
                                                    label = "Rotate",
                                                    percentText = "${selectedCard.rotationDeg.roundToInt()}°",
                                                    value = selectedCard.rotationDeg,
                                                    valueRange = -55f..55f,
                                                    onValueChange = { newRot ->
                                                        val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                        if (idx >= 0) cardItems[idx] = cardItems[idx].copy(rotationDeg = newRot)
                                                    },
                                                )
                                            }
                                            if (abs(selectedCard.tiltXDeg) > 0.5f ||
                                                abs(selectedCard.tiltYDeg) > 0.5f ||
                                                abs(selectedCard.rotationDeg) > 0.5f
                                            ) {
                                                PosterChip(
                                                    label = "Flat",
                                                    selected = false,
                                                    onClick = {
                                                        val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                        if (idx >= 0) {
                                                            cardItems[idx] = cardItems[idx].copy(
                                                                tiltXDeg = 0f,
                                                                tiltYDeg = 0f,
                                                                rotationDeg = 0f,
                                                            )
                                                        }
                                                    },
                                                )
                                            }
                                            PosterActionPill(
                                                label = "Front",
                                                selected = false,
                                                icon = Icons.Rounded.FlipToFront,
                                                onClick = {
                                                    val idx = cardItems.indexOfFirst { it.id == selectedCard.id }
                                                    if (idx in 0 until cardItems.lastIndex) {
                                                        val c = cardItems.removeAt(idx)
                                                        cardItems.add(c)
                                                    }
                                                },
                                            )
                                            PosterActionPill(
                                                label = "Drop",
                                                selected = false,
                                                icon = Icons.Rounded.Close,
                                                onClick = {
                                                    cardItems.removeAll { it.id == selectedCard.id }
                                                    selectedCardId = cardItems.lastOrNull()?.id
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            PosterToolTab.STYLE -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ShareCardAspect.entries.forEach { opt ->
                                        PosterChip(
                                            label = opt.label,
                                            selected = aspect == opt,
                                            onClick = {
                                                aspect = opt
                                                if (cardItems.isNotEmpty()) {
                                                    reflowCardsToPreset(
                                                        tracks = cardItems.map { it.track },
                                                        preset = activeLayoutPreset,
                                                        targetAspect = opt,
                                                    )
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(ShareCardStyle.entries, key = { it.name }) { opt ->
                                        PosterChip(
                                            label = opt.label,
                                            selected = cardStyle == opt,
                                            onClick = { cardStyle = opt },
                                        )
                                    }
                                }
                            }

                            PosterToolTab.EFFECTS -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    PosterActionPill(
                                        label = if (subjectCutoutEnabled) "Behind Subject On" else "Behind Subject Off",
                                        selected = subjectCutoutEnabled,
                                        icon = Icons.Rounded.Layers,
                                        onClick = { subjectCutoutEnabled = !subjectCutoutEnabled },
                                        modifier = Modifier.weight(1.3f),
                                    )
                                    PosterActionPill(
                                        label = if (showWatermark) "Watermark On" else "Watermark Off",
                                        selected = showWatermark,
                                        icon = Icons.Rounded.MusicNote,
                                        onClick = { showWatermark = !showWatermark },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                AnimatedVisibility(
                                    visible = subjectCutoutEnabled,
                                    enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                                    exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "Subject Detection Mode",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = palette.textSecondary,
                                            )
                                            val sourceBadge = when {
                                                extractingCutout -> cutoutStatusText
                                                cutoutSource == SubjectCutoutSource.MLKIT -> "AI Cutout"
                                                cutoutSource == SubjectCutoutSource.MLKIT_ENHANCED -> "Enhanced AI"
                                                cutoutSource == SubjectCutoutSource.SALIENT_FALLBACK -> "Smart Cutout"
                                                else -> null
                                            }
                                            if (sourceBadge != null) {
                                                Text(
                                                    text = sourceBadge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = palette.accent,
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            SubjectDetectionMode.entries.forEach { detMode ->
                                                PosterChip(
                                                    label = detMode.label,
                                                    selected = subjectDetectionMode == detMode,
                                                    onClick = { subjectDetectionMode = detMode },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                        BackdropSliderRow(
                                            label = "Subject Sensitivity",
                                            percentText = "${(subjectSensitivity * 100f).roundToInt()}%",
                                            value = subjectSensitivity,
                                            valueRange = 0f..1f,
                                            onValueChange = { subjectSensitivity = it },
                                        )
                                        Text(
                                            text = "Subject Outline & Glow",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.textSecondary,
                                        )
                                        LazyRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            items(SubjectCutoutEffect.entries, key = { it.name }) { fx ->
                                                PosterChip(
                                                    label = fx.label,
                                                    selected = cutoutEffect == fx,
                                                    onClick = { cutoutEffect = fx },
                                                )
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text = "Frame Overlay",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                )
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(PosterParticleEffect.entries, key = { it.name }) { fx ->
                                        PosterActionPill(
                                            label = fx.label,
                                            selected = particleEffect == fx,
                                            icon = fx.studioIcon(),
                                            onClick = { particleEffect = fx },
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = particleEffect != PosterParticleEffect.NONE,
                                    enter = fadeIn(tween(160)) + expandVertically(tween(180)),
                                    exit = fadeOut(tween(130)) + shrinkVertically(tween(160)),
                                ) {
                                    BackdropSliderRow(
                                        label = "Overlay Intensity",
                                        percentText = "${(overlayIntensity * 100f).roundToInt()}%",
                                        value = overlayIntensity,
                                        valueRange = 0.2f..1f,
                                        onValueChange = { overlayIntensity = it },
                                    )
                                }
                            }

                            PosterToolTab.SONGS -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${cardItems.size} of 5 selected",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(
                                            onClick = {
                                                val first5 = (seedTracks + catalogTracks).distinctBy { it.id }.take(5)
                                                reflowCardsToPreset(
                                                    tracks = first5,
                                                    preset = activeLayoutPreset,
                                                    focusTrackId = first5.firstOrNull()?.id,
                                                )
                                            },
                                        ) {
                                            Text("First 5", color = palette.accent)
                                        }
                                        if (cardItems.isNotEmpty()) {
                                            TextButton(
                                                onClick = {
                                                    cardItems.clear()
                                                    selectedCardId = null
                                                },
                                            ) {
                                                Text("Clear", color = palette.textSecondary)
                                            }
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = songFilter,
                                    onValueChange = { q ->
                                        songFilter = q
                                        if (q.trim().length >= 2) {
                                            onSearchOnlineSongs(q.trim())
                                        }
                                    },
                                    placeholder = { Text("Search songs to add...", maxLines = 1) },
                                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    trailingIcon = {
                                        if (songFilter.isNotEmpty()) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Clear search",
                                                modifier = Modifier
                                                    .size(18.dp)
                                                    .clickable { songFilter = "" },
                                            )
                                        }
                                    },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { inputFocused = it.isFocused },
                                )
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (allowUnboundedLazyColumn) Modifier.weight(1f) else Modifier.height(176.dp)),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(selectableCatalog, key = { "pc_${it.id}" }) { song ->
                                        val picked = song.id in selectedIds
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .ferricGlassSurface(
                                                    palette = palette,
                                                    cornerRadius = 10.dp,
                                                    accentGlow = if (picked) palette.accent else Color.Unspecified,
                                                    fallbackColor = if (picked) palette.accent.copy(alpha = 0.18f) else palette.elevated,
                                                )
                                                .clickable {
                                                    if (picked) {
                                                        val remaining = cardItems.filter { it.track.id != song.id }.map { it.track }
                                                        if (remaining.isEmpty()) {
                                                            cardItems.clear()
                                                            selectedCardId = null
                                                        } else {
                                                            reflowCardsToPreset(
                                                                tracks = remaining,
                                                                preset = activeLayoutPreset,
                                                                focusTrackId = if (selectedCardId == song.id) remaining.lastOrNull()?.id else selectedCardId,
                                                            )
                                                        }
                                                    } else if (cardItems.size < 5) {
                                                        val nextTracks = cardItems.map { it.track } + song
                                                        reflowCardsToPreset(
                                                            tracks = nextTracks,
                                                            preset = activeLayoutPreset,
                                                            focusTrackId = song.id,
                                                        )
                                                    } else {
                                                        onMessage("Maximum 5 music cards per poster")
                                                    }
                                                },
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                ArtworkThumb(url = song.thumbnailUrl, size = 34.dp, cornerRadius = 8.dp)
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = song.title,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                                                        color = palette.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = song.artist,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = palette.textSecondary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                Icon(
                                                    imageVector = if (picked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                                    contentDescription = if (picked) "Selected" else "Select",
                                                    tint = if (picked) palette.accent else palette.textSecondary,
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } // end AnimatedContent
            }

            // Export Poster Buttons (Save PNG + Share Poster)
            val performSaveCollage = {
                if (!exporting) {
                    if (cardItems.isEmpty()) {
                        onMessage("Pick at least 1 song for your poster")
                    } else {
                        exporting = true
                        scope.launch {
                            val res = ShareCardRenderer.saveCollageToGalleryPng(
                                context = context,
                                items = cardItems.toList(),
                                aspect = aspect,
                                coverShade = coverShade,
                                style = cardStyle,
                                fontFamilyName = palette.fontFamilyName,
                                editorialMode = palette.editorialMode,
                                showWatermark = showWatermark,
                                particleEffect = particleEffect,
                                overlayIntensity = overlayIntensity,
                                customBackgroundUri = customBgUri,
                                backdropTrackCoverUrl = fixedCoverBgUrl,
                                bgDarken = bgDarken,
                                bgBlurFraction = bgBlurFraction,
                                subjectCutoutEnabled = subjectCutoutEnabled,
                                subjectCutoutEffect = cutoutEffect,
                                subjectDetectionMode = subjectDetectionMode,
                                subjectSensitivity = subjectSensitivity,
                                bgOffsetX = effBgOx,
                                bgOffsetY = effBgOy,
                                bgScale = effBgScale,
                            )
                            exporting = false
                            res.onSuccess { path -> onMessage("Saved poster to $path") }
                                .onFailure { err -> onMessage("Poster save failed: ${err.message}") }
                        }
                    }
                }
            }
            val writeStorageLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) performSaveCollage() else onMessage("Storage permission needed on Android 9")
            }
            val onAccent = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
            if (!isImeVisible && !inputFocused) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            if (exporting) return@OutlinedButton
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                            ) {
                                writeStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else {
                                performSaveCollage()
                            }
                        },
                        enabled = !exporting && cardItems.isNotEmpty(),
                        border = BorderStroke(1.dp, palette.accent),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save PNG", color = palette.accent)
                    }

                    Button(
                        onClick = {
                            if (exporting) return@Button
                            if (cardItems.isEmpty()) {
                                onMessage("Pick at least 1 song for your poster")
                                return@Button
                            }
                            exporting = true
                            scope.launch {
                                val res = ShareCardRenderer.renderAndShareCollagePng(
                                    context = context,
                                    items = cardItems.toList(),
                                    aspect = aspect,
                                    coverShade = coverShade,
                                    style = cardStyle,
                                    fontFamilyName = palette.fontFamilyName,
                                    editorialMode = palette.editorialMode,
                                    showWatermark = showWatermark,
                                    particleEffect = particleEffect,
                                    overlayIntensity = overlayIntensity,
                                    customBackgroundUri = customBgUri,
                                    backdropTrackCoverUrl = fixedCoverBgUrl,
                                    bgDarken = bgDarken,
                                    bgBlurFraction = bgBlurFraction,
                                    subjectCutoutEnabled = subjectCutoutEnabled,
                                    subjectCutoutEffect = cutoutEffect,
                                    subjectDetectionMode = subjectDetectionMode,
                                    subjectSensitivity = subjectSensitivity,
                                    bgOffsetX = effBgOx,
                                    bgOffsetY = effBgOy,
                                    bgScale = effBgScale,
                                )
                                exporting = false
                                res.onFailure { err -> onMessage("Share poster failed: ${err.message}") }
                            }
                        },
                        enabled = !exporting && cardItems.isNotEmpty(),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = onAccent,
                        ),
                        modifier = Modifier.weight(1.3f),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (exporting) "Rendering..." else "Share Poster")
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun PosterCardContentPreview(item: ShareCollageItem) {
    val track = item.track
    val textShadow = Shadow(color = Color.Black.copy(alpha = 0.62f), offset = Offset(0f, 1.2f), blurRadius = 3.5f)
    when (item.variant) {
        CollageCardVariant.WIDGET_PLAYER -> {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val padX = (maxWidth * 0.085f).coerceIn(6.dp, 11.dp)
                val artSize = minOf(maxWidth - padX * 2f, maxHeight * 0.45f).coerceAtLeast(32.dp)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = padX, vertical = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_ferric_mark_outline),
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.92f),
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = "Ferric",
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.94f),
                            )
                        }
                        Text(
                            text = "•••",
                            fontSize = 8.sp,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }
                    ArtworkThumb(
                        url = track.thumbnailUrl,
                        size = artSize,
                        cornerRadius = 8.dp,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.labelSmall.copy(shadow = textShadow),
                                fontSize = 10.sp,
                                lineHeight = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.labelSmall.copy(shadow = textShadow),
                                fontSize = 8.sp,
                                lineHeight = 9.5.sp,
                                color = Color(0xFFDCE1EC),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.FavoriteBorder,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(11.dp),
                        )
                    }
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val dotX = (maxWidth * 0.42f).coerceIn(2.5.dp, (maxWidth - 2.5.dp).coerceAtLeast(2.5.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .align(Alignment.CenterStart)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.28f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.42f)
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(Color.White),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .offset(x = dotX - 2.5.dp)
                                .size(5.dp)
                                .align(Alignment.CenterStart)
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.FastRewind, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                        Icon(Icons.Rounded.Pause, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Icon(Icons.Rounded.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeDown, contentDescription = null, tint = Color.White.copy(alpha = 0.78f), modifier = Modifier.size(9.dp))
                        BoxWithConstraints(modifier = Modifier.weight(1f)) {
                            val vDotX = (maxWidth * 0.72f).coerceIn(2.dp, (maxWidth - 2.dp).coerceAtLeast(2.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.2.dp)
                                    .align(Alignment.CenterStart)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.24f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.72f)
                                        .height(2.2.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.90f)),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .offset(x = vDotX - 2.dp)
                                    .size(4.dp)
                                    .align(Alignment.CenterStart)
                                    .clip(CircleShape)
                                    .background(Color.White),
                            )
                        }
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = Color.White.copy(alpha = 0.78f), modifier = Modifier.size(9.dp))
                    }
                }
            }
        }
        CollageCardVariant.LYRIC_CARD -> {
            val quoteText = item.lyricExcerpt.trim().ifBlank { "\"${track.title}\"" }
            val lyricFontSize = when {
                quoteText.length > 100 -> 9.5.sp
                quoteText.length > 55 -> 11.sp
                else -> 12.5.sp
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    ArtworkThumb(url = track.thumbnailUrl, size = 28.dp, cornerRadius = 6.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.labelSmall.copy(shadow = textShadow),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.labelSmall.copy(shadow = textShadow),
                            fontSize = 8.5.sp,
                            color = Color(0xFFDCE1EC),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = quoteText,
                    style = MaterialTheme.typography.bodySmall.copy(shadow = textShadow),
                    fontSize = lyricFontSize,
                    lineHeight = (lyricFontSize.value + 3f).sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.fillMaxHeight(),
                )
            }
        }
        CollageCardVariant.VINYL_DISC -> {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val pad = (maxWidth * 0.055f).coerceIn(6.dp, 11.dp)
                val sleeveSide = (maxHeight - pad * 2f - 24.dp).coerceAtLeast(36.dp)
                val discSize = sleeveSide * 0.92f
                val labelSize = discSize * 0.34f
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(pad),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(sleeveSide),
                    ) {
                        Box(
                            modifier = Modifier
                                .offset(x = sleeveSide * 0.40f, y = (sleeveSide - discSize) * 0.5f)
                                .size(discSize),
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val r = size.minDimension * 0.5f
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            Color(0xFF22242A),
                                            Color(0xFF101115),
                                            Color(0xFF1A1C22),
                                            Color(0xFF0B0C0F),
                                        ),
                                        center = center,
                                        radius = r,
                                    ),
                                )
                                drawCircle(
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.White.copy(alpha = 0.16f),
                                            Color.Transparent,
                                            Color.White.copy(alpha = 0.10f),
                                            Color.Transparent,
                                        ),
                                    ),
                                )
                                for (ring in 1..5) {
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.14f),
                                        radius = r * (0.45f + ring * 0.095f),
                                        style = Stroke(width = 0.9f),
                                    )
                                }
                            }
                            ArtworkThumb(
                                url = track.thumbnailUrl,
                                size = labelSize,
                                cornerRadius = labelSize * 0.5f,
                                modifier = Modifier.border(0.8.dp, Color.White.copy(alpha = 0.56f), CircleShape),
                            )
                            Box(
                                modifier = Modifier
                                    .size(4.5.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF101115)),
                            )
                        }
                        ArtworkThumb(
                            url = track.thumbnailUrl,
                            size = sleeveSide,
                            cornerRadius = 7.dp,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .border(0.9.dp, Color.White.copy(alpha = 0.46f), RoundedCornerShape(7.dp)),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.labelSmall.copy(shadow = textShadow),
                            fontSize = 10.sp,
                            lineHeight = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${track.artist}  ·  LP 33⅓",
                            style = MaterialTheme.typography.labelSmall.copy(shadow = textShadow),
                            fontSize = 7.5.sp,
                            lineHeight = 9.sp,
                            color = Color(0xFFDCE1EC),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        CollageCardVariant.MINI_PILL -> {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ArtworkThumb(url = track.thumbnailUrl, size = 28.dp, cornerRadius = 14.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.artist,
                        fontSize = 8.sp,
                        color = Color(0xFFDCE1EC),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.Rounded.Pause, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
            }
        }
    }
}

@Composable
internal fun OutsideWatermarkOverlay(
    aspect: ShareCardAspect,
    modifier: Modifier = Modifier,
) {
    val wmShadow = Shadow(
        color = Color.Black.copy(alpha = 0.65f),
        offset = Offset(0f, 1.5f),
        blurRadius = 4.5f,
    )
    val wmColor = Color.White.copy(alpha = 0.92f)
    Row(
        modifier = modifier
            .padding(bottom = if (aspect == ShareCardAspect.STORY_9_16) 13.dp else 9.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(R.drawable.ic_ferric_mark_outline),
                contentDescription = null,
                tint = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier
                    .size(15.dp)
                    .offset(y = 0.8.dp),
            )
            Icon(
                painter = painterResource(R.drawable.ic_ferric_mark_outline),
                contentDescription = null,
                tint = wmColor,
                modifier = Modifier.size(15.dp),
            )
        }
        Text(
            text = "FERRIC",
            style = MaterialTheme.typography.labelSmall.copy(shadow = wmShadow),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.4.sp,
            color = wmColor,
        )
    }
}

@Composable
internal fun BackdropSliderRow(
    label: String,
    percentText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val palette = LocalFerricPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = palette.textPrimary)
            Text(percentText, style = MaterialTheme.typography.labelMedium, color = palette.accent, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
                inactiveTrackColor = palette.border,
            ),
            modifier = Modifier.height(24.dp),
        )
    }
}

@Composable
private fun PosterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    if (selected) {
        val onAccent = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = palette.accent,
            border = BorderStroke(1.dp, palette.accent),
            modifier = modifier
                .height(33.dp)
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onClick),
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = onAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        Box(
            modifier = modifier
                .height(33.dp)
                .ferricGlassSurface(palette = palette, cornerRadius = 999.dp, fallbackColor = palette.elevated)
                .clickable(onClick = onClick)
                .padding(horizontal = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PosterActionPill(
    label: String,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    val onAccent = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
    val mod = if (selected) {
        modifier
            .height(35.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(palette.accent)
            .border(1.dp, palette.accent, RoundedCornerShape(999.dp))
    } else {
        modifier
            .height(35.dp)
            .ferricGlassSurface(palette = palette, cornerRadius = 999.dp, fallbackColor = palette.elevated)
    }
    Row(
        modifier = mod
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) onAccent else palette.accent,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) onAccent else palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private data class PosterCardPose(
    val ox: Float,
    val oy: Float,
    val scale: Float,
    val rotZ: Float,
    val tiltX: Float,
    val tiltY: Float,
)

private fun computePosterPresetPose(
    preset: PosterLayoutPreset,
    idx: Int,
    total: Int,
): PosterCardPose {
    val n = total.coerceIn(1, 5)
    return when (preset) {
        PosterLayoutPreset.CORNERS -> when (n) {
            1 -> PosterCardPose(0f, 0.01f, 0.98f, -3f, 4f, -10f)
            2 -> if (idx == 0) {
                PosterCardPose(-0.22f, -0.17f, 0.84f, -7f, -5f, 13f)
            } else {
                PosterCardPose(0.22f, 0.16f, 0.84f, 6f, 6f, -13f)
            }
            3 -> when (idx) {
                0 -> PosterCardPose(-0.24f, -0.21f, 0.78f, -8f, -6f, 14f)
                1 -> PosterCardPose(0.24f, -0.16f, 0.78f, 8f, -5f, -14f)
                else -> PosterCardPose(0f, 0.21f, 0.82f, -2f, 8f, 0f)
            }
            4 -> when (idx) {
                0 -> PosterCardPose(-0.25f, -0.23f, 0.74f, -7f, -6f, 14f)
                1 -> PosterCardPose(0.25f, -0.23f, 0.74f, 7f, -6f, -14f)
                2 -> PosterCardPose(-0.25f, 0.19f, 0.74f, 6f, 6f, 14f)
                else -> PosterCardPose(0.25f, 0.19f, 0.74f, -6f, 6f, -14f)
            }
            else -> when (idx) {
                0 -> PosterCardPose(-0.26f, -0.25f, 0.71f, -8f, -6f, 14f)
                1 -> PosterCardPose(0.26f, -0.25f, 0.71f, 8f, -6f, -14f)
                2 -> PosterCardPose(-0.26f, 0.20f, 0.71f, 6f, 6f, 14f)
                3 -> PosterCardPose(0.26f, 0.20f, 0.71f, -6f, 6f, -14f)
                else -> PosterCardPose(0f, -0.02f, 0.78f, 0f, 4f, 0f)
            }
        }

        PosterLayoutPreset.ORBIT -> when (n) {
            1 -> PosterCardPose(0f, -0.02f, 0.96f, 4f, -5f, -12f)
            2 -> if (idx == 0) {
                PosterCardPose(-0.25f, -0.08f, 0.80f, -9f, -4f, 18f)
            } else {
                PosterCardPose(0.25f, 0.08f, 0.80f, 9f, 4f, -18f)
            }
            else -> {
                val angleDeg = -90.0 + (360.0 * idx / n.toDouble())
                val rad = Math.toRadians(angleDeg)
                val rx = if (n >= 5) 0.28f else 0.26f
                val ry = if (n >= 5) 0.26f else 0.23f
                val cx = (kotlin.math.cos(rad) * rx).toFloat()
                val cy = (kotlin.math.sin(rad) * ry).toFloat() - 0.02f
                val sc = when (n) {
                    3 -> 0.76f
                    4 -> 0.72f
                    else -> 0.66f
                }
                val rotZ = (kotlin.math.sin(rad * 2.0) * 9.0).toFloat()
                val tiltY = (-kotlin.math.cos(rad) * 18.0).toFloat()
                val tiltX = (kotlin.math.sin(rad) * 10.0).toFloat()
                PosterCardPose(cx, cy, sc, rotZ, tiltX, tiltY)
            }
        }

        PosterLayoutPreset.COVERFLOW -> when (n) {
            1 -> PosterCardPose(0f, 0f, 1.0f, 0f, 5f, 0f)
            2 -> if (idx == 0) {
                PosterCardPose(-0.21f, -0.02f, 0.82f, -3f, 2f, 24f)
            } else {
                PosterCardPose(0.21f, 0.02f, 0.82f, 3f, 2f, -24f)
            }
            else -> {
                // Reorder so outer wings render beneath the forward-facing centerpiece
                val mid = (n - 1) * 0.5f
                val rel = idx - mid // negative = left wing, 0 = center, positive = right wing
                val absRel = abs(rel)
                val stepX = when (n) {
                    3 -> 0.24f
                    4 -> 0.18f
                    else -> 0.155f
                }
                val ox = rel * stepX
                val oy = absRel * 0.045f - 0.03f
                val sc = (0.88f - absRel * 0.105f).coerceIn(0.62f, 0.90f)
                val tiltY = (-rel * 16f).coerceIn(-32f, 32f)
                val tiltX = (5f - absRel * 2.5f).coerceIn(-4f, 6f)
                val rotZ = (rel * 3.2f).coerceIn(-8f, 8f)
                PosterCardPose(ox, oy, sc, rotZ, tiltX, tiltY)
            }
        }

        PosterLayoutPreset.SHOWCASE -> when (n) {
            1 -> PosterCardPose(0f, 0f, 1.02f, 0f, 6f, -8f)
            2 -> if (idx == 0) {
                PosterCardPose(-0.04f, -0.15f, 0.88f, -3f, -4f, 6f)
            } else {
                PosterCardPose(0.15f, 0.20f, 0.74f, 7f, 7f, -15f)
            }
            3 -> when (idx) {
                0 -> PosterCardPose(0f, -0.17f, 0.86f, 0f, -5f, 0f)
                1 -> PosterCardPose(-0.23f, 0.19f, 0.70f, -9f, 7f, 15f)
                else -> PosterCardPose(0.23f, 0.19f, 0.70f, 9f, 7f, -15f)
            }
            else -> {
                if (idx == 0) {
                    PosterCardPose(0f, -0.19f, 0.82f, 0f, -5f, 0f)
                } else {
                    val subCount = n - 1
                    val subIdx = idx - 1
                    val rel = subIdx - (subCount - 1) * 0.5f
                    val spread = if (subCount >= 4) 0.175f else 0.21f
                    val ox = rel * spread
                    val oy = 0.18f + abs(rel) * 0.032f
                    val sc = if (subCount >= 4) 0.62f else 0.66f
                    val rotZ = rel * 6.5f
                    val tiltY = (-rel * 11f).coerceIn(-20f, 20f)
                    PosterCardPose(ox, oy, sc, rotZ, 7f, tiltY)
                }
            }
        }

        PosterLayoutPreset.DIAGONAL -> when (n) {
            1 -> PosterCardPose(0.01f, 0f, 0.96f, -8f, 5f, 14f)
            else -> {
                val frac = (idx / (n - 1).toFloat()) * 2f - 1f // -1 .. +1
                val ox = frac * (if (n >= 4) 0.25f else 0.22f)
                val oy = frac * (if (n >= 4) 0.26f else 0.22f) - 0.02f
                val sc = when (n) {
                    2 -> 0.84f
                    3 -> 0.77f
                    4 -> 0.71f
                    else -> 0.65f
                }
                val rotZ = if (idx % 2 == 0) -7.5f else 6.5f
                val tiltY = (-frac * 16f).coerceIn(-18f, 18f)
                val tiltX = (frac * 8f).coerceIn(-9f, 9f)
                PosterCardPose(ox, oy, sc, rotZ, tiltX, tiltY)
            }
        }

        PosterLayoutPreset.STACKED -> when (n) {
            1 -> PosterCardPose(0f, 0f, 0.98f, 3f, 5f, 9f)
            else -> {
                val mid = (n - 1) * 0.5f
                val rel = idx - mid
                val norm = rel / mid.coerceAtLeast(1f)
                val ox = norm * (if (n >= 4) 0.20f else 0.16f)
                val oy = (norm * norm) * 0.09f - 0.04f + (idx - mid) * 0.03f
                val sc = when (n) {
                    2 -> 0.86f
                    3 -> 0.80f
                    4 -> 0.75f
                    else -> 0.70f
                }
                val rotZ = norm * 16f
                val tiltY = (-norm * 16f).coerceIn(-18f, 18f)
                val tiltX = (4f + norm * 3f).coerceIn(-6f, 9f)
                PosterCardPose(ox, oy, sc, rotZ, tiltX, tiltY)
            }
        }

        PosterLayoutPreset.MAGAZINE -> when (n) {
            1 -> PosterCardPose(-0.04f, 0.02f, 0.95f, -4f, 5f, 12f)
            2 -> if (idx == 0) {
                PosterCardPose(-0.15f, -0.10f, 0.90f, -4f, -3f, 10f)
            } else {
                PosterCardPose(0.24f, 0.19f, 0.68f, 8f, 7f, -16f)
            }
            3 -> when (idx) {
                0 -> PosterCardPose(-0.16f, -0.06f, 0.88f, -3f, -2f, 10f)
                1 -> PosterCardPose(0.25f, -0.22f, 0.64f, 7f, -6f, -16f)
                else -> PosterCardPose(0.24f, 0.20f, 0.66f, -6f, 7f, -15f)
            }
            4 -> when (idx) {
                0 -> PosterCardPose(-0.17f, -0.12f, 0.84f, -4f, -4f, 11f)
                1 -> PosterCardPose(0.25f, -0.24f, 0.62f, 8f, -6f, -16f)
                2 -> PosterCardPose(0.24f, 0.06f, 0.64f, -5f, 3f, -15f)
                else -> PosterCardPose(-0.12f, 0.24f, 0.66f, 6f, 8f, 9f)
            }
            else -> when (idx) {
                0 -> PosterCardPose(-0.17f, -0.14f, 0.80f, -4f, -4f, 11f)
                1 -> PosterCardPose(0.25f, -0.25f, 0.60f, 8f, -6f, -16f)
                2 -> PosterCardPose(0.26f, 0.01f, 0.60f, -5f, 2f, -16f)
                3 -> PosterCardPose(0.22f, 0.24f, 0.60f, 7f, 8f, -14f)
                else -> PosterCardPose(-0.20f, 0.21f, 0.64f, 6f, 7f, 13f)
            }
        }

        PosterLayoutPreset.POLAROID -> when (n) {
            1 -> PosterCardPose(0.02f, -0.01f, 0.94f, 6f, 4f, -11f)
            2 -> if (idx == 0) {
                PosterCardPose(-0.20f, -0.14f, 0.82f, -12f, -4f, 12f)
            } else {
                PosterCardPose(0.19f, 0.15f, 0.80f, 11f, 5f, -12f)
            }
            3 -> when (idx) {
                0 -> PosterCardPose(-0.24f, -0.20f, 0.76f, -14f, -5f, 14f)
                1 -> PosterCardPose(0.23f, -0.04f, 0.74f, 12f, 2f, -15f)
                else -> PosterCardPose(-0.10f, 0.21f, 0.76f, 7f, 7f, 8f)
            }
            4 -> when (idx) {
                0 -> PosterCardPose(-0.24f, -0.24f, 0.72f, -13f, -6f, 13f)
                1 -> PosterCardPose(0.23f, -0.18f, 0.70f, 11f, -4f, -14f)
                2 -> PosterCardPose(-0.20f, 0.16f, 0.72f, 10f, 6f, 12f)
                else -> PosterCardPose(0.22f, 0.22f, 0.70f, -11f, 7f, -13f)
            }
            else -> when (idx) {
                0 -> PosterCardPose(-0.25f, -0.25f, 0.68f, -14f, -6f, 14f)
                1 -> PosterCardPose(0.25f, -0.22f, 0.67f, 12f, -5f, -14f)
                2 -> PosterCardPose(-0.24f, 0.18f, 0.68f, 11f, 6f, 13f)
                3 -> PosterCardPose(0.24f, 0.21f, 0.67f, -10f, 7f, -13f)
                else -> PosterCardPose(0.02f, -0.02f, 0.74f, -5f, 4f, -4f)
            }
        }
    }
}

private fun buildInitialCollageLayout(
    tracks: List<FfiTrack>,
    preset: PosterLayoutPreset,
    aspect: ShareCardAspect = ShareCardAspect.STORY_9_16,
): List<ShareCollageItem> {
    val limited = tracks.take(5)
    val n = limited.size
    val yFactor = if (aspect == ShareCardAspect.SQUARE_1_1) 0.76f else 1f
    val sFactor = if (aspect == ShareCardAspect.SQUARE_1_1) 0.90f else 1f
    val items = limited.mapIndexed { idx, track ->
        val pose = computePosterPresetPose(preset, idx, n)
        ShareCollageItem(
            id = track.id,
            track = track,
            variant = CollageCardVariant.WIDGET_PLAYER,
            offsetXNorm = pose.ox.coerceIn(-0.42f, 0.42f),
            offsetYNorm = (pose.oy * yFactor).coerceIn(-0.42f, 0.42f),
            scale = (pose.scale * sFactor).coerceIn(0.48f, 1.30f),
            rotationDeg = pose.rotZ,
            tiltXDeg = pose.tiltX,
            tiltYDeg = pose.tiltY,
            behindSubject = true,
        )
    }
    // For CoverFlow, draw outer wing cards first so the center hero floats cleanly on top
    return if (preset == PosterLayoutPreset.COVERFLOW && items.size >= 3) {
        items.sortedByDescending { abs(it.offsetXNorm) }
    } else {
        items
    }
}
