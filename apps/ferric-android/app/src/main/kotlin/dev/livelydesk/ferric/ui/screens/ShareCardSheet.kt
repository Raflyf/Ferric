package dev.livelydesk.ferric.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CameraRoll
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterFrames
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import androidx.core.content.ContextCompat
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Precision
import dev.livelydesk.ferric.core.PlaybackUiState
import dev.livelydesk.ferric.core.activeDisplayTrack
import dev.livelydesk.ferric.ui.components.ArtworkThumb
import dev.livelydesk.ferric.ui.theme.FERRIC_MOTION_MS
import dev.livelydesk.ferric.ui.theme.FerricEaseOut
import dev.livelydesk.ferric.ui.theme.FerricVisualPalette
import dev.livelydesk.ferric.ui.theme.GlassTier
import dev.livelydesk.ferric.ui.theme.LocalBackdropState
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.blockUnderlyingTouches
import dev.livelydesk.ferric.ui.theme.ferricBackdropSource
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.ui.theme.ferricLiquidGlass
import dev.livelydesk.ferric.ui.theme.rememberFerricBackdropState
import dev.livelydesk.ferric.util.PosterParticleEffect
import dev.livelydesk.ferric.util.ShareCardAspect
import dev.livelydesk.ferric.util.ShareCardRenderer
import dev.livelydesk.ferric.util.ShareCardStyle
import dev.livelydesk.ferric.util.ShareLyricsChoreographer
import dev.livelydesk.ferric.util.ShareVideoLayout
import dev.livelydesk.ferric.util.ShareVideoRenderer
import dev.livelydesk.ferric.util.TimedLyricCue
import java.io.File
import java.util.Locale
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.ferric_mobile_ffi.FfiLyricsState
import uniffi.ferric_mobile_ffi.FfiTrack

enum class ShareStudioMode(val label: String) {
    PHOTO("Photo"),
    VIDEO("Video"),
    POSTER("Poster"),
}

internal fun PosterParticleEffect.studioIcon(): androidx.compose.ui.graphics.vector.ImageVector = when (this) {
    PosterParticleEffect.NONE -> Icons.Rounded.Block
    PosterParticleEffect.STARDUST -> Icons.Rounded.AutoAwesome
    PosterParticleEffect.HEARTS -> Icons.Rounded.Favorite
    PosterParticleEffect.EMBERS -> Icons.Rounded.LocalFireDepartment
    PosterParticleEffect.AURORA_BOKEH -> Icons.Rounded.BlurOn
    PosterParticleEffect.LIGHT_LEAKS -> Icons.Rounded.WbSunny
    PosterParticleEffect.PRISM_SHARDS -> Icons.Rounded.Diamond
    PosterParticleEffect.FILM_GRAIN -> Icons.Rounded.Grain
    PosterParticleEffect.NEON_BEAMS -> Icons.Rounded.Bolt
    PosterParticleEffect.CONFETTI -> Icons.Rounded.Celebration
    PosterParticleEffect.GALLERY_MAT -> Icons.Rounded.FilterFrames
    PosterParticleEffect.FILM_35MM -> Icons.Rounded.CameraRoll
    PosterParticleEffect.VINYL_PRESS -> Icons.Rounded.Album
    PosterParticleEffect.INSTANT_MOUNT -> Icons.Rounded.CropFree
    PosterParticleEffect.SWISS_GRID -> Icons.Rounded.GridOn
}

internal fun computeSharePreviewAudioGain(
    localVolume: Float,
    eqEnabled: Boolean,
    eqPreampDb: Float,
): Float {
    val base = if (localVolume.isFinite()) localVolume.coerceIn(0f, 1f) else 1f
    val eqScale = if (eqEnabled && eqPreampDb.isFinite() && eqPreampDb < 0f) {
        10.0.pow(eqPreampDb.coerceIn(-18f, 0f).toDouble() / 20.0).toFloat()
    } else {
        1f
    }
    return (base * eqScale).coerceIn(0f, 1f)
}

@Composable
fun ShareCardSheet(
    state: PlaybackUiState,
    initialPositionMs: Long = 0L,
    initialMode: ShareStudioMode = ShareStudioMode.PHOTO,
    seedTracks: List<FfiTrack> = emptyList(),
    seedTitle: String? = null,
    seedCoverUrl: String? = null,
    onExportAudioClipWav: suspend (track: FfiTrack, startMs: Long, durationMs: Long, outWavPath: String) -> Result<Long> = { _, _, _, _ ->
        Result.failure(IllegalStateException("Audio clip exporter unavailable"))
    },
    onFetchTrackLyrics: suspend (track: FfiTrack) -> Result<FfiLyricsState> = {
        Result.failure(IllegalStateException("Track lyrics loader unavailable"))
    },
    onPauseMainPlayback: () -> Unit = {},
    onSearchSongs: (String) -> Unit = {},
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalFerricPalette.current
    val scope = rememberCoroutineScope()
    val track = state.activeDisplayTrack() ?: seedTracks.firstOrNull() ?: state.tracks.firstOrNull() ?: return

    var mode by remember(initialMode, seedTitle) { mutableStateOf(initialMode) }

    var fetchedLyrics by remember(track.id) { mutableStateOf<FfiLyricsState?>(null) }
    var lyricsLoading by remember(track.id) { mutableStateOf(false) }

    val stateLyricsReady = track.id == state.activeDisplayTrack()?.id && state.lyricsState.lines.isNotEmpty()
    LaunchedEffect(track.id, stateLyricsReady) {
        if (stateLyricsReady) {
            lyricsLoading = false
        } else if (fetchedLyrics == null) {
            lyricsLoading = true
            val res = onFetchTrackLyrics(track)
            fetchedLyrics = res.getOrNull()
            lyricsLoading = false
        }
    }

    val resolvedLyricsState: FfiLyricsState? = when {
        stateLyricsReady -> state.lyricsState
        fetchedLyrics != null -> fetchedLyrics
        track.id == state.activeDisplayTrack()?.id -> state.lyricsState
        else -> null
    }

    val rawLines = resolvedLyricsState?.lines.orEmpty()
    val indexedNonBlank = remember(track.id, rawLines.size) {
        rawLines.mapNotNull { line ->
            val trimmed = line.text.trim()
            if (trimmed.isNotEmpty()) line.timestampMs.toLong() to trimmed else null
        }
    }
    val allLines = remember(indexedNonBlank) { indexedNonBlank.map { it.second } }
    val isSyncedLyrics = resolvedLyricsState?.isSynced == true
    val lyricsOffsetMs = resolvedLyricsState?.offsetMs ?: 0L

    val initialActiveIdx = remember(track.id, indexedNonBlank.size, isSyncedLyrics) {
        if (!isSyncedLyrics || indexedNonBlank.isEmpty()) {
            0
        } else {
            val eff = (initialPositionMs + lyricsOffsetMs).coerceAtLeast(0L)
            var found = 0
            for (i in indexedNonBlank.indices) {
                if (indexedNonBlank[i].first <= eff) found = i else break
            }
            found
        }
    }

    val selectedIndices = remember(track.id, allLines.size) {
        mutableStateListOf<Int>().apply {
            val start = (initialActiveIdx - 1).coerceAtLeast(0)
            val end = minOf(allLines.lastIndex, start + 2)
            for (i in start..end) add(i)
        }
    }
    var aspect by remember { mutableStateOf(ShareCardAspect.STORY_9_16) }
    var style by remember { mutableStateOf(ShareCardStyle.LIQUID_GLASS) }
    var frameOverlay by remember { mutableStateOf(PosterParticleEffect.NONE) }
    var overlayIntensity by remember { mutableFloatStateOf(0.85f) }
    var centerAlignLyrics by remember { mutableStateOf(false) }
    var showWatermark by remember { mutableStateOf(true) }
    var customBackgroundUri by remember { mutableStateOf<Uri?>(null) }
    var bgOffsetX by remember { mutableFloatStateOf(0f) }
    var bgOffsetY by remember { mutableFloatStateOf(0f) }
    var bgScale by remember { mutableFloatStateOf(1f) }
    var cardScale by remember { mutableFloatStateOf(1f) }
    var cardTiltYDeg by remember { mutableFloatStateOf(0f) }
    var cardTiltXDeg by remember { mutableFloatStateOf(0f) }
    var cardRotationDeg by remember { mutableFloatStateOf(0f) }
    var bgIntrinsicSize by remember { mutableStateOf(Size.Unspecified) }
    var exporting by remember { mutableStateOf(false) }

    // Video state + Real hardware preview audio player
    var videoLayout by remember { mutableStateOf(ShareVideoLayout.PLAYER_LYRICS) }
    var videoDurationSec by remember { mutableIntStateOf(15) }
    var videoStartMs by remember(track.id, initialActiveIdx) {
        val anchor = indexedNonBlank.getOrNull(initialActiveIdx)?.first ?: initialPositionMs
        val maxStart = (track.durationMs.toLong() - 10_000L).coerceAtLeast(0L)
        val clamped = (anchor - 500L).coerceAtLeast(0L)
        mutableLongStateOf(if (maxStart > 0L) clamped.coerceAtMost(maxStart) else clamped)
    }
    var videoPreviewPlaying by remember { mutableStateOf(true) }
    var videoPreviewOffsetMs by remember { mutableLongStateOf(0L) }
    var videoExportProgress by remember { mutableFloatStateOf(0f) }
    var videoExportStage by remember { mutableStateOf("") }

    var previewAudioReady by remember { mutableStateOf(false) }
    var previewAudioLoading by remember { mutableStateOf(false) }
    var preparedClipKey by remember { mutableStateOf("") }
    val previewAudioFile = remember(context) {
        val dir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
        File(dir, "ferric_preview_clip.wav")
    }
    val mediaPlayerHolder = remember { arrayOfNulls<MediaPlayer>(1) }
    val previewFileLock = remember { Any() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val latestPauseMainPlayback by rememberUpdatedState(onPauseMainPlayback)
    val previewAudioGain = remember(state.localVolume, state.eqConfig?.enabled, state.eqConfig?.preampDb) {
        computeSharePreviewAudioGain(
            localVolume = state.localVolume,
            eqEnabled = state.eqConfig?.enabled == true,
            eqPreampDb = state.eqConfig?.preampDb ?: 0f,
        )
    }
    val previewReplayGainEnabled = state.dspSettings?.replayGain == true

    fun releasePreviewPlayer(deleteCacheFile: Boolean = false) {
        val oldMp = mediaPlayerHolder[0]
        mediaPlayerHolder[0] = null
        previewAudioReady = false
        if (oldMp != null || deleteCacheFile) {
            CoroutineScope(Dispatchers.IO).launch {
                oldMp?.let { mp ->
                    try {
                        runCatching { mp.setOnErrorListener { _, _, _ -> true } }
                        runCatching { if (mp.isPlaying) mp.stop() }
                        runCatching { mp.reset() }
                    } finally {
                        runCatching { mp.release() }
                    }
                }
                if (deleteCacheFile) {
                    synchronized(previewFileLock) {
                        runCatching { previewAudioFile.delete() }
                    }
                }
            }
        }
    }

    // Pause looping preview audio whenever the Activity stops (Home/lock screen/app switch).
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                videoPreviewPlaying = false
                mediaPlayerHolder[0]?.let { mp ->
                    runCatching { if (mp.isPlaying) mp.pause() }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Pause main music playback after transition settles so entering Video never drops slide frames.
    LaunchedEffect(mode) {
        if (mode == ShareStudioMode.VIDEO) {
            delay(250L)
            latestPauseMainPlayback()
        } else {
            releasePreviewPlayer()
        }
    }

    // Prepare real clipped preview WAV (debounced past transition + scrubbing) and prepare MediaPlayer on IO.
    LaunchedEffect(mode, track.id, videoStartMs, videoDurationSec, previewReplayGainEnabled) {
        if (mode != ShareStudioMode.VIDEO) return@LaunchedEffect
        releasePreviewPlayer()
        val targetKey = "${track.id}_${videoStartMs}_${videoDurationSec}_$previewReplayGainEnabled"
        previewAudioLoading = true
        delay(270L)

        if (preparedClipKey != targetKey || !previewAudioFile.exists() || previewAudioFile.length() < 44L) {
            val res = onExportAudioClipWav(
                track,
                videoStartMs,
                videoDurationSec * 1_000L,
                previewAudioFile.absolutePath,
            )
            if (res.isFailure) {
                previewAudioLoading = false
                return@LaunchedEffect
            }
            preparedClipKey = targetKey
        }

        val mp = withContext(Dispatchers.IO) {
            var candidate: MediaPlayer? = null
            try {
                val created = MediaPlayer()
                candidate = created
                created.setOnErrorListener { _, _, _ -> true }
                created.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                synchronized(previewFileLock) {
                    created.setDataSource(previewAudioFile.absolutePath)
                }
                created.isLooping = true
                created.prepare()
                created.setVolume(previewAudioGain, previewAudioGain)
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                    runCatching { created.release() }
                    candidate = null
                    null
                } else {
                    candidate = null
                    created
                }
            } catch (t: Throwable) {
                candidate?.let { c -> runCatching { c.release() } }
                if (t is kotlinx.coroutines.CancellationException) throw t
                null
            }
        }
        if (mp == null) {
            previewAudioLoading = false
            return@LaunchedEffect
        }
        if (!isActive || mode != ShareStudioMode.VIDEO) {
            CoroutineScope(Dispatchers.IO).launch { runCatching { mp.release() } }
            previewAudioLoading = false
            return@LaunchedEffect
        }
        mediaPlayerHolder[0] = mp
        previewAudioReady = true
        previewAudioLoading = false
        videoPreviewOffsetMs = 0L
        if (videoPreviewPlaying) {
            runCatching { mp.start() }
        }
    }

    LaunchedEffect(previewAudioGain, previewAudioReady) {
        mediaPlayerHolder[0]?.let { mp ->
            runCatching { mp.setVolume(previewAudioGain, previewAudioGain) }
        }
    }

    // Sync MediaPlayer start/pause immediately with button toggle & sync lyric timeline to audio hardware clock.
    LaunchedEffect(mode, videoPreviewPlaying, previewAudioReady, videoDurationSec) {
        val mp = mediaPlayerHolder[0]
        if (mode == ShareStudioMode.VIDEO && previewAudioReady && mp != null) {
            runCatching {
                if (videoPreviewPlaying && !mp.isPlaying) mp.start()
                else if (!videoPreviewPlaying && mp.isPlaying) mp.pause()
            }
        }
        if (mode != ShareStudioMode.VIDEO || !videoPreviewPlaying) return@LaunchedEffect
        val totalMs = videoDurationSec * 1_000L
        while (isActive) {
            delay(25L)
            val activeMp = mediaPlayerHolder[0]
            if (previewAudioReady && activeMp != null) {
                val pos = runCatching { activeMp.currentPosition.toLong() }.getOrDefault(videoPreviewOffsetMs)
                videoPreviewOffsetMs = pos.coerceIn(0L, totalMs)
            } else {
                val next = videoPreviewOffsetMs + 25L
                videoPreviewOffsetMs = if (next >= totalMs) 0L else next
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            releasePreviewPlayer(deleteCacheFile = true)
        }
    }

    val galleryBgPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            customBackgroundUri = uri
            bgOffsetX = 0f
            bgOffsetY = 0f
            bgScale = 1f
            bgIntrinsicSize = Size.Unspecified
            if (style == ShareCardStyle.AMOLED) {
                style = ShareCardStyle.LIQUID_GLASS
            }
        }
    }

    val selectedLines = selectedIndices.sorted().mapNotNull { allLines.getOrNull(it) }
    val studioChromeBackdrop = rememberFerricBackdropState()
    dev.livelydesk.ferric.ui.theme.LegacyStaticBackdropBlurEffect(
        backdrop = studioChromeBackdrop,
        debounceMs = 120L,
        blurRadius = 9,
        saturation = 1.34f,
    )
    var photoDockLyricsTab by remember(track.id) { mutableStateOf(true) }
    var photoLyricsExpanded by remember { mutableStateOf(false) }
    var photoShowPlayback by remember { mutableStateOf(true) }
    val outerCorner = (palette.cornerRadiusDp.value * 0.9f).coerceIn(14f, 24f).dp
    val usesOpticalGlass = style == ShareCardStyle.LIQUID_GLASS || style == ShareCardStyle.FROSTED
    val cardCorner = if (usesOpticalGlass) {
        22.dp
    } else {
        (palette.cornerRadiusDp.value * 0.85f).coerceIn(10f, 22f).dp
    }
    val liquidPreviewPalette = remember(state.coverShade, palette.fontFamilyName, palette.editorialMode) {
        FerricVisualPalette(
            isLight = false,
            isLiquidGlass = true,
            glassOpacity = 0.66f,
            glassTint = state.coverShade.glassTint,
            accent = state.coverShade.accent,
            cornerRadiusDp = 24.dp,
            editorialMode = palette.editorialMode,
            fontFamilyName = palette.fontFamilyName,
        )
    }

    val posterCatalogTracks = remember(
        seedTracks,
        state.currentTrack,
        state.upNext,
        state.likedTracks,
        state.recentTracks,
        state.homeState.quickPicks,
        state.searchResults.onlineTracks,
        state.searchResults.localTracks,
        state.tracks,
    ) {
        val out = LinkedHashMap<String, FfiTrack>()
        for (list in listOf(
            seedTracks,
            listOfNotNull(state.currentTrack),
            state.upNext,
            state.likedTracks,
            state.recentTracks,
            state.homeState.quickPicks,
            state.searchResults.onlineTracks,
            state.searchResults.localTracks,
            state.tracks,
        )) {
            for (item in list) {
                out.putIfAbsent(item.id, item)
            }
        }
        out.values.toList()
    }

    // Full-Screen Studio Container with dedicated backdrop layer so top Liquid Glass pill genuinely refracts
    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockUnderlyingTouches()
            .background(Color(0xFF08090E)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .ferricBackdropSource(studioChromeBackdrop),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                state.coverShade.accent.copy(alpha = 0.44f),
                                state.coverShade.orb1.copy(alpha = 0.48f),
                                Color(0xFF08090E),
                            ),
                            center = Offset(320f, 180f),
                            radius = 960f,
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                state.coverShade.accent.copy(alpha = 0.22f),
                                state.coverShade.orb1.copy(alpha = 0.26f),
                                state.coverShade.accent.copy(alpha = 0.16f),
                            ),
                        ),
                    ),
            )
        }
        CompositionLocalProvider(LocalBackdropState provides studioChromeBackdrop) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Spacious Full-Screen Header (locked height so Photo/Video/Poster never shift vertically)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    IconButton(
                        onClick = {
                            releasePreviewPlayer()
                            onDismiss()
                        },
                        modifier = Modifier
                            .size(38.dp)
                            .ferricLiquidGlass(
                                cornerRadius = 999.dp,
                                blurRadius = 6.dp,
                                refractionHeight = 12.dp,
                                refractionAmount = 12.dp,
                                chromaticDispersion = 0.72f,
                                veilScale = 0.42f,
                                alwaysGlass = true,
                                tier = GlassTier.HERO_LENS,
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close studio",
                            tint = Color.White,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Text(
                        text = when (mode) {
                            ShareStudioMode.PHOTO -> "Share Lyrics Card"
                            ShareStudioMode.VIDEO -> "Lyric Video Studio"
                            ShareStudioMode.POSTER -> seedTitle?.let { "Poster · $it" } ?: "Poster Studio"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AnimatedVisibility(
                    visible = mode == ShareStudioMode.PHOTO,
                    enter = fadeIn(tween(150, easing = FerricEaseOut)),
                    exit = fadeOut(tween(120, easing = FerricEaseOut)),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (allLines.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable {
                                        selectedIndices.clear()
                                        val start = (initialActiveIdx - 1).coerceAtLeast(0)
                                        val end = minOf(allLines.lastIndex, start + 2)
                                        for (i in start..end) selectedIndices.add(i)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                Text("Now", style = MaterialTheme.typography.labelLarge, color = palette.accent)
                            }
                        }
                        if (selectedIndices.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { selectedIndices.clear() }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                Text("Clear (${selectedIndices.size})", style = MaterialTheme.typography.labelLarge, color = palette.textSecondary)
                            }
                        }
                    }
                }
            }

            // Optical Liquid Glass Segmented Switcher: Photo · Video · Poster
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .ferricLiquidGlass(
                        cornerRadius = 999.dp,
                        blurRadius = 8.dp,
                        refractionHeight = 16.dp,
                        refractionAmount = 16.dp,
                        chromaticDispersion = 0.85f,
                        saturation = 1.50f,
                        veilScale = 0.36f,
                        alwaysGlass = true,
                        tier = GlassTier.HERO_LENS,
                    ),
            ) {
                val modes = ShareStudioMode.entries
                val selectedIdx = modes.indexOf(mode).coerceAtLeast(0)
                val segWidth = (maxWidth - 6.dp) / modes.size.toFloat()
                val pillOffsetState = animateDpAsState(
                    targetValue = 3.dp + segWidth * selectedIdx,
                    animationSpec = tween(durationMillis = 220, easing = FerricEaseOut),
                    label = "shareModeSegPill",
                )
                Box(
                    modifier = Modifier
                        .offset {
                            androidx.compose.ui.unit.IntOffset(
                                pillOffsetState.value.roundToPx(),
                                3.dp.roundToPx(),
                            )
                        }
                        .width(segWidth)
                        .height(36.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.24f),
                                    palette.accent.copy(alpha = 0.26f),
                                ),
                            ),
                        )
                        .border(0.9.dp, Color.White.copy(alpha = 0.44f), RoundedCornerShape(999.dp)),
                )
                Row(modifier = Modifier.fillMaxSize().padding(horizontal = 3.dp)) {
                    modes.forEach { m ->
                        val active = mode == m
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { mode = m },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = m.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) Color.White else Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = mode,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds(),
                transitionSpec = {
                    val forward = targetState.ordinal >= initialState.ordinal
                    ((fadeIn(tween(220, easing = FerricEaseOut)) +
                        slideInHorizontally(tween(240, easing = FerricEaseOut)) { w -> if (forward) w / 8 else -w / 8 })
                        .togetherWith(
                            fadeOut(tween(170, easing = FerricEaseOut)) +
                                slideOutHorizontally(tween(200, easing = FerricEaseOut)) { w -> if (forward) -w / 10 else w / 10 },
                        ))
                        .using(SizeTransform(clip = true))
                },
                label = "shareModeStudioSwap",
            ) { activeMode ->
                if (activeMode == ShareStudioMode.POSTER) {
                    val posterSeeds = remember(seedTracks, track.id) {
                        if (seedTracks.isNotEmpty()) seedTracks else listOf(track)
                    }
                    ShareCollageEditor(
                        seedTracks = posterSeeds,
                        catalogTracks = posterCatalogTracks,
                        defaultCoverUrl = seedCoverUrl ?: track.thumbnailUrl,
                        coverShade = state.coverShade,
                        onFetchTrackLyrics = onFetchTrackLyrics,
                        onSearchOnlineSongs = onSearchSongs,
                        onMessage = onMessage,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    val cardBackdrop = rememberFerricBackdropState()
                    dev.livelydesk.ferric.ui.theme.LegacyStaticBackdropBlurEffect(
                        backdrop = cardBackdrop,
                        enabled = usesOpticalGlass,
                        debounceMs = 90L,
                        blurRadius = if (style == ShareCardStyle.FROSTED) 14 else 9,
                        saturation = if (style == ShareCardStyle.FROSTED) 1.28f else 1.38f,
                    )
                    val pickerListState = rememberLazyListState(
                        initialFirstVisibleItemIndex = (initialActiveIdx - 1).coerceAtLeast(0),
                    )
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val responsiveDockHeight = (maxHeight * 0.40f).coerceIn(252.dp, 340.dp)
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val effectiveVideoLayout = videoLayout

                        val videoCues = remember(activeMode, track.id, indexedNonBlank, isSyncedLyrics, lyricsOffsetMs, videoStartMs, videoDurationSec) {
                            if (activeMode == ShareStudioMode.VIDEO) {
                                ShareLyricsChoreographer.normalizeTimedCues(
                                    rawTimedLines = indexedNonBlank,
                                    isSynced = isSyncedLyrics,
                                    offsetMs = lyricsOffsetMs,
                                    track = track,
                                    clipStartMs = videoStartMs,
                                    clipDurationMs = videoDurationSec * 1_000L,
                                )
                            } else {
                                emptyList()
                            }
                        }

                        val showPreviewStage = !(activeMode == ShareStudioMode.PHOTO && photoDockLyricsTab && photoLyricsExpanded)
                        if (showPreviewStage) {
                            // Spacious Full-Height Preview Viewport
                            BoxWithConstraints(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                val canvasAspect = if (aspect == ShareCardAspect.STORY_9_16) 9f / 16f else 1f
                                val stageW = minOf(maxWidth, maxHeight * canvasAspect)
                                val stageH = stageW / canvasAspect
                                val density = LocalDensity.current
                                val stageWidthPx = with(density) { stageW.toPx() }.coerceAtLeast(1f)
                                val stageHeightPx = with(density) { stageH.toPx() }.coerceAtLeast(1f)

                                LaunchedEffect(bgScale, bgIntrinsicSize, aspect, customBackgroundUri) {
                                    if (customBackgroundUri != null) {
                                        val (cx, cy) = clampBackdropOffsets(
                                            offsetX = bgOffsetX,
                                            offsetY = bgOffsetY,
                                            scale = bgScale,
                                            stageW = stageWidthPx,
                                            stageH = stageHeightPx,
                                            intrinsicSize = bgIntrinsicSize,
                                        )
                                        bgOffsetX = cx
                                        bgOffsetY = cy
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(stageW, stageH)
                                        .animateContentSize(animationSpec = tween(FERRIC_MOTION_MS, easing = FerricEaseOut))
                                        .clip(RoundedCornerShape(outerCorner)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val bgModel: Any? = customBackgroundUri ?: track.thumbnailUrl
                                    val effBgOx = if (customBackgroundUri != null) bgOffsetX else 0f
                                    val effBgOy = if (customBackgroundUri != null) bgOffsetY else 0f
                                    val effBgScale = if (customBackgroundUri != null) bgScale else 1f
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .ferricBackdropSource(cardBackdrop)
                                            .backdropPanZoomGesture(
                                                enabled = customBackgroundUri != null && style != ShareCardStyle.AMOLED,
                                                stageWidthPx = stageWidthPx,
                                                stageHeightPx = stageHeightPx,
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
                                        when (style) {
                                            ShareCardStyle.AMOLED -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(Color.Black),
                                                )
                                            }
                                            ShareCardStyle.ADAPTIVE_GRADIENT -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(
                                                            Brush.linearGradient(
                                                                listOf(
                                                                    state.coverShade.accent,
                                                                    state.coverShade.orb1,
                                                                    Color(0xFF0A0B10),
                                                                ),
                                                            ),
                                                        ),
                                                )
                                                if (customBackgroundUri != null) {
                                                    SharePannableBackdrop(
                                                        model = customBackgroundUri!!,
                                                        offsetX = effBgOx,
                                                        offsetY = effBgOy,
                                                        scale = effBgScale,
                                                        onIntrinsicSizeKnown = { bgIntrinsicSize = it },
                                                    )
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .background(
                                                                Brush.verticalGradient(
                                                                    colors = listOf(
                                                                        state.coverShade.accent.copy(alpha = 0.24f),
                                                                        Color.Black.copy(alpha = 0.16f),
                                                                        Color(0xFF0A0B10).copy(alpha = 0.56f),
                                                                    ),
                                                                ),
                                                            ),
                                                    )
                                                }
                                            }
                                            ShareCardStyle.LIQUID_GLASS,
                                            ShareCardStyle.FROSTED,
                                            -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(
                                                            Brush.radialGradient(
                                                                colors = listOf(
                                                                    state.coverShade.accent.copy(alpha = 0.65f),
                                                                    state.coverShade.orb1.copy(alpha = 0.80f),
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
                                                        onIntrinsicSizeKnown = {
                                                            if (customBackgroundUri != null) {
                                                                bgIntrinsicSize = it
                                                            }
                                                        },
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(
                                                            Brush.verticalGradient(
                                                                colors = listOf(
                                                                    Color.Black.copy(alpha = 0.12f),
                                                                    Color.Black.copy(alpha = 0.04f),
                                                                    Color.Black.copy(alpha = 0.30f),
                                                                ),
                                                            ),
                                                        ),
                                                )
                                            }
                                        }
                                    }

                                    // Floating Crystal Lens Card
                                    CompositionLocalProvider(
                                        LocalBackdropState provides cardBackdrop,
                                        LocalFerricPalette provides (if (usesOpticalGlass) liquidPreviewPalette else palette),
                                    ) {
                                        val cardTopPad by animateDpAsState(
                                            targetValue = if (aspect == ShareCardAspect.SQUARE_1_1 && showWatermark) 6.dp else 14.dp,
                                            animationSpec = tween(220, easing = FerricEaseOut),
                                            label = "scCardTop",
                                        )
                                        val cardBottomPad by animateDpAsState(
                                            targetValue = if (aspect == ShareCardAspect.SQUARE_1_1 && showWatermark) 24.dp else 14.dp,
                                            animationSpec = tween(220, easing = FerricEaseOut),
                                            label = "scCardBot",
                                        )
                                        val cardSidePad by animateDpAsState(
                                            targetValue = if (activeMode == ShareStudioMode.PHOTO && aspect == ShareCardAspect.SQUARE_1_1) 24.dp else 14.dp,
                                            animationSpec = tween(220, easing = FerricEaseOut),
                                            label = "scCardSide",
                                        )
                                        val fixedCardH by animateDpAsState(
                                            targetValue = if (aspect == ShareCardAspect.STORY_9_16) stageH * 0.65f else stageH * 0.82f,
                                            animationSpec = tween(240, easing = FerricEaseOut),
                                            label = "scCardH",
                                        )
                                        val effCardScale = cardScale.coerceIn(0.65f, 1.05f)
                                        val baseCardW = (stageW - cardSidePad * 2).coerceAtLeast(160.dp)
                                        val cardTransformKey =
                                            effCardScale.toBits().toLong() xor
                                                (cardRotationDeg.toBits().toLong() shl 11) xor
                                                (cardTiltXDeg.toBits().toLong() shl 22) xor
                                                (cardTiltYDeg.toBits().toLong() shl 33)
                                        // Keep layout dimensions fixed and apply cardScale via GPU graphicsLayer so dragging
                                        // the Card Size slider runs at 120 FPS with zero relayout, text reflow, or shader flicker.
                                        val cardModifier = when (style) {
                                            ShareCardStyle.LIQUID_GLASS -> Modifier
                                                .fillMaxSize()
                                                .shadow(
                                                    elevation = 14.dp,
                                                    shape = RoundedCornerShape(cardCorner),
                                                    ambientColor = Color.Black.copy(alpha = 0.42f),
                                                    spotColor = Color.Black.copy(alpha = 0.52f),
                                                )
                                                .ferricLiquidGlass(
                                                    cornerRadius = cardCorner,
                                                    blurRadius = 2.dp,
                                                    refractionHeight = 20.dp,
                                                    refractionAmount = 18.dp,
                                                    chromaticDispersion = 0f,
                                                    saturation = 1.24f,
                                                    anchorAlphaOverride = 0.08f,
                                                    alwaysGlass = true,
                                                    tier = GlassTier.HERO_LENS,
                                                    sharpDiagonals = false,
                                                    compensateParentTransform = true,
                                                    transformKey = cardTransformKey,
                                                    iosGlassOptics = true,
                                                )
                                            ShareCardStyle.FROSTED -> Modifier
                                                .fillMaxSize()
                                                .shadow(
                                                    elevation = 14.dp,
                                                    shape = RoundedCornerShape(cardCorner),
                                                    ambientColor = Color.Black.copy(alpha = 0.42f),
                                                    spotColor = Color.Black.copy(alpha = 0.50f),
                                                )
                                                .ferricLiquidGlass(
                                                    cornerRadius = cardCorner,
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
                                                    transformKey = cardTransformKey,
                                                )
                                            ShareCardStyle.AMOLED -> Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(cardCorner))
                                                .background(Color(0xFF0C0C10))
                                                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(cardCorner))
                                            ShareCardStyle.ADAPTIVE_GRADIENT -> Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(cardCorner))
                                                .background(Color.Black.copy(alpha = 0.44f))
                                                .border(1.dp, Color.White.copy(alpha = 0.26f), RoundedCornerShape(cardCorner))
                                        }

                                        val glassTextShadow = if (usesOpticalGlass) {
                                            Shadow(
                                                color = Color.Black.copy(alpha = 0.52f),
                                                offset = Offset(0f, 1.5f),
                                                blurRadius = 4.5f,
                                            )
                                        } else {
                                            null
                                        }

                                        val tiltMag = kotlin.math.hypot(cardTiltXDeg.toDouble(), cardTiltYDeg.toDouble()).toFloat()
                                        val stageWidthPx = with(density) { stageW.toPx() }.coerceAtLeast(1f)
                                        Box(
                                            modifier = Modifier
                                                .padding(top = cardTopPad, bottom = cardBottomPad)
                                                .width(baseCardW)
                                                .height(fixedCardH)
                                                .graphicsLayer {
                                                    cameraDistance = (stageWidthPx * ShareCardRenderer.SHARE_3D_CAMERA_RATIO).coerceAtLeast(16f)
                                                    scaleX = effCardScale
                                                    scaleY = effCardScale
                                                    rotationY = cardTiltYDeg
                                                    rotationX = cardTiltXDeg
                                                    rotationZ = cardRotationDeg
                                                },
                                        ) {
                                        if (tiltMag >= 1.5f) {
                                            val edgeScale = (tiltMag / 26f).coerceIn(0f, 1f)
                                            val rimDx = ((-cardTiltYDeg / 28f).coerceIn(-1f, 1f) * (4.5f * edgeScale)).dp
                                            val rimDy = ((cardTiltXDeg / 24f).coerceIn(-1f, 1f) * (4.5f * edgeScale)).dp
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .offset(x = rimDx, y = rimDy)
                                                    .clip(RoundedCornerShape(cardCorner))
                                                    .background(Color(0xFF0A0E18).copy(alpha = 0.28f * edgeScale))
                                                    .border(
                                                        1.1.dp,
                                                        Color(0xFFE4F0FF).copy(alpha = 0.42f * edgeScale),
                                                        RoundedCornerShape(cardCorner),
                                                    ),
                                            )
                                        }
                                        Box(modifier = cardModifier) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(14.dp),
                                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    ArtworkThumb(url = track.thumbnailUrl, size = 38.dp, cornerRadius = 8.dp)
                                                    Spacer(Modifier.width(9.dp))
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = track.title,
                                                            style = MaterialTheme.typography.titleSmall.copy(shadow = glassTextShadow),
                                                            fontSize = 13.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = Color.White,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = track.artist,
                                                            style = MaterialTheme.typography.labelSmall.copy(shadow = glassTextShadow),
                                                            fontSize = 11.sp,
                                                            color = Color(0xFFDCE1EC),
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }

                                                if (activeMode == ShareStudioMode.PHOTO) {
                                                    Column(modifier = Modifier.fillMaxSize()) {
                                                        val previewLines = if (selectedLines.isEmpty()) listOf("\"${track.title}\"") else selectedLines
                                                        val totalChars = previewLines.sumOf { it.length }
                                                        val basePhotoSp = when {
                                                            totalChars > 180 -> 11.5f
                                                            totalChars > 110 -> 13f
                                                            else -> 14.5f
                                                        }
                                                        val photoFontSize = basePhotoSp.sp
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .weight(1f),
                                                            contentAlignment = if (centerAlignLyrics) Alignment.Center else Alignment.CenterStart,
                                                        ) {
                                                            Column(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                horizontalAlignment = if (centerAlignLyrics) Alignment.CenterHorizontally else Alignment.Start,
                                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                                            ) {
                                                                previewLines.forEach { line ->
                                                                    Text(
                                                                        text = line,
                                                                        style = MaterialTheme.typography.titleMedium.copy(shadow = glassTextShadow),
                                                                        fontSize = photoFontSize,
                                                                        lineHeight = (basePhotoSp + 3.5f).sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        textAlign = if (centerAlignLyrics) TextAlign.Center else TextAlign.Start,
                                                                        color = Color.White,
                                                                        modifier = Modifier.fillMaxWidth(),
                                                                    )
                                                                }
                                                            }
                                                        }
                                                        AnimatedVisibility(
                                                            visible = photoShowPlayback,
                                                            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                                                            exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
                                                        ) {
                                                            val photoDurMs = track.durationMs.toLong()
                                                                .coerceAtLeast(initialPositionMs)
                                                                .coerceAtLeast(180_000L)
                                                            val photoPosMs = if (initialPositionMs > 0L) {
                                                                initialPositionMs.coerceIn(0L, photoDurMs)
                                                            } else {
                                                                (photoDurMs * 0.38f).toLong()
                                                            }
                                                            ShareCardPlaybackFooter(
                                                                currentPosMs = photoPosMs,
                                                                totalDurationMs = photoDurMs,
                                                                isPlaying = state.isPlaying,
                                                                cardScale = 1f,
                                                            )
                                                        }
                                                    }
                                                } else {
                                                    ShareVideoLiveLyricBody(
                                                        cues = videoCues,
                                                        videoStartMs = videoStartMs,
                                                        offsetProvider = { videoPreviewOffsetMs },
                                                        glassTextShadow = glassTextShadow,
                                                        showPlayerControls = effectiveVideoLayout == ShareVideoLayout.PLAYER_LYRICS,
                                                        totalTrackDurMs = track.durationMs.toLong().coerceAtLeast((videoStartMs + videoDurationSec * 1_000L).coerceAtLeast(15_000L)),
                                                        videoPreviewPlaying = videoPreviewPlaying,
                                                        cardScale = 1f,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                }
                                            }
                                            if (tiltMag >= 1.2f) {
                                                val glareIntensity = (tiltMag / 26f).coerceIn(0.18f, 1f)
                                                val shiftFrac = (0.5f + cardTiltYDeg / 56f - cardTiltXDeg / 64f).coerceIn(0.14f, 0.86f)
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .clip(RoundedCornerShape(cardCorner))
                                                        .background(
                                                            Brush.linearGradient(
                                                                colorStops = arrayOf(
                                                                    (shiftFrac - 0.34f).coerceIn(0f, 0.88f) to Color.Transparent,
                                                                    shiftFrac to Color.White.copy(alpha = 0.26f * glareIntensity),
                                                                    (shiftFrac + 0.34f).coerceIn(0.12f, 1f) to Color.Transparent,
                                                                ),
                                                            ),
                                                        ),
                                                )
                                            }
                                        }
                                        }
                                    }

                                    if (frameOverlay != PosterParticleEffect.NONE) {
                                        val overlayAccentArgb = state.coverShade.accent.toArgb()
                                        val overlayMeta = track.artist.trim().uppercase().ifBlank { "FERRIC ARCHIVE" }
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            drawIntoCanvas { drawCanvas ->
                                                ShareCardRenderer.drawPosterParticleEffects(
                                                    canvas = drawCanvas.nativeCanvas,
                                                    w = size.width,
                                                    h = size.height,
                                                    cardRimCorners = listOf(size.width * 0.86f to size.height * 0.22f),
                                                    effect = frameOverlay,
                                                    accentArgb = overlayAccentArgb,
                                                    intensity = overlayIntensity,
                                                    metaLabel = overlayMeta,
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
                        } // end if (showPreviewStage)

                        // Responsive Liquid Glass Studio Control Dock for Photo & Video Modes
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (!showPreviewStage) Modifier.weight(1f) else Modifier.height(responsiveDockHeight))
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
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            if (activeMode == ShareStudioMode.VIDEO) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val audioTag = when {
                                        previewAudioLoading -> "Preparing sound..."
                                        previewAudioReady && videoPreviewPlaying -> "Pause Audio"
                                        previewAudioReady -> "Play Audio"
                                        videoPreviewPlaying -> "Pause"
                                        else -> "Play"
                                    }
                                    ShareVideoPlaybackChip(
                                        audioTag = audioTag,
                                        durationSec = videoDurationSec,
                                        playing = videoPreviewPlaying,
                                        offsetProvider = { videoPreviewOffsetMs },
                                        onClick = { videoPreviewPlaying = !videoPreviewPlaying },
                                        modifier = Modifier.width(236.dp),
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SharePillOption(
                                        label = "Lyrics (${selectedIndices.size}/5)",
                                        selected = photoDockLyricsTab,
                                        onClick = { photoDockLyricsTab = true },
                                        modifier = Modifier.weight(1f),
                                    )
                                    SharePillOption(
                                        label = "Style & Backdrop",
                                        selected = !photoDockLyricsTab,
                                        onClick = { photoDockLyricsTab = false },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            val sharedStyleAndBackdropControls: @Composable ColumnScope.() -> Unit = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ShareCardAspect.entries.forEach { opt ->
                                        SharePillOption(
                                            label = opt.label,
                                            selected = aspect == opt,
                                            onClick = { aspect = opt },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(ShareCardStyle.entries, key = { it.name }) { opt ->
                                        SharePillOption(
                                            label = opt.label,
                                            selected = style == opt,
                                            onClick = { style = opt },
                                        )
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
                                        val fxIcon = fx.studioIcon()
                                        val active = frameOverlay == fx
                                        val onAcc = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
                                        Row(
                                            modifier = (if (active) {
                                                Modifier
                                                    .height(34.dp)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(palette.accent)
                                                    .border(1.dp, palette.accent, RoundedCornerShape(999.dp))
                                            } else {
                                                Modifier
                                                    .height(34.dp)
                                                    .ferricGlassSurface(palette = palette, cornerRadius = 999.dp, fallbackColor = palette.elevated)
                                            })
                                                .clickable { frameOverlay = fx }
                                                .padding(horizontal = 11.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = fxIcon,
                                                contentDescription = null,
                                                tint = if (active) onAcc else palette.accent,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = fx.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                                color = if (active) onAcc else palette.textPrimary,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                AnimatedVisibility(
                                    visible = frameOverlay != PosterParticleEffect.NONE,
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
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SharePillOption(
                                        label = if (customBackgroundUri != null) "Gallery Photo" else "Custom BG",
                                        selected = customBackgroundUri != null,
                                        onClick = {
                                            (context.applicationContext as? dev.livelydesk.ferric.FerricApp)?.suppressNextResumeSplash()
                                            galleryBgPicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                            )
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (customBackgroundUri != null) {
                                        SharePillOption(
                                            label = "Use Cover",
                                            selected = false,
                                            onClick = {
                                                customBackgroundUri = null
                                                bgOffsetX = 0f
                                                bgOffsetY = 0f
                                                bgScale = 1f
                                                bgIntrinsicSize = Size.Unspecified
                                            },
                                            modifier = Modifier.weight(0.85f),
                                        )
                                    }
                                    SharePillOption(
                                        label = if (showWatermark) "Watermark On" else "Watermark Off",
                                        selected = showWatermark,
                                        onClick = { showWatermark = !showWatermark },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (customBackgroundUri != null && style != ShareCardStyle.AMOLED) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Drag or pinch photo to adjust framing",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.textSecondary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (abs(bgOffsetX) > 0.002f || abs(bgOffsetY) > 0.002f || bgScale > 1.01f) {
                                            SharePillOption(
                                                label = "Center BG",
                                                selected = false,
                                                onClick = {
                                                    bgOffsetX = 0f
                                                    bgOffsetY = 0f
                                                    bgScale = 1f
                                                },
                                                modifier = Modifier.width(102.dp),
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
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val hasCardTransform = abs(cardScale - 1f) > 0.01f ||
                                        abs(cardTiltYDeg) > 0.5f ||
                                        abs(cardTiltXDeg) > 0.5f ||
                                        abs(cardRotationDeg) > 0.5f
                                    if (hasCardTransform) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End,
                                        ) {
                                            SharePillOption(
                                                label = "Reset 3D & Size",
                                                selected = false,
                                                onClick = {
                                                    cardScale = 1f
                                                    cardTiltYDeg = 0f
                                                    cardTiltXDeg = 0f
                                                    cardRotationDeg = 0f
                                                },
                                                modifier = Modifier.width(136.dp),
                                            )
                                        }
                                    }
                                    BackdropSliderRow(
                                        label = "Card Size",
                                        percentText = "${(cardScale * 100f).roundToInt()}%",
                                        value = cardScale,
                                        valueRange = 0.65f..1.05f,
                                        onValueChange = { cardScale = it },
                                    )
                                    BackdropSliderRow(
                                        label = "3D Tilt Horizontal",
                                        percentText = "${cardTiltYDeg.roundToInt()}°",
                                        value = cardTiltYDeg,
                                        valueRange = -28f..28f,
                                        onValueChange = { cardTiltYDeg = it },
                                    )
                                    BackdropSliderRow(
                                        label = "3D Tilt Vertical",
                                        percentText = "${cardTiltXDeg.roundToInt()}°",
                                        value = cardTiltXDeg,
                                        valueRange = -22f..22f,
                                        onValueChange = { cardTiltXDeg = it },
                                    )
                                    BackdropSliderRow(
                                        label = "Rotate",
                                        percentText = "${cardRotationDeg.roundToInt()}°",
                                        value = cardRotationDeg,
                                        valueRange = -20f..20f,
                                        onValueChange = { cardRotationDeg = it },
                                    )
                                }
                            }

                            if (activeMode == ShareStudioMode.PHOTO) {
                                AnimatedContent(
                                    targetState = photoDockLyricsTab,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .clipToBounds(),
                                    transitionSpec = {
                                        val forward = !targetState && initialState
                                        ((fadeIn(tween(200, easing = FerricEaseOut)) +
                                            slideInHorizontally(tween(220, easing = FerricEaseOut)) { w -> if (forward) w / 8 else -w / 8 })
                                            .togetherWith(
                                                fadeOut(tween(140, easing = FerricEaseOut)) +
                                                    slideOutHorizontally(tween(180, easing = FerricEaseOut)) { w -> if (forward) -w / 10 else w / 10 },
                                            ))
                                            .using(SizeTransform(clip = true))
                                    },
                                    label = "scPhotoDockSubTabSwap",
                                ) { dockLyrics ->
                                    if (dockLyrics) {
                                        Column(
                                            modifier = Modifier.fillMaxSize(),
                                            verticalArrangement = Arrangement.spacedBy(7.dp),
                                        ) {
                                            if (allLines.isEmpty()) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .ferricGlassSurface(palette = palette, cornerRadius = 12.dp, fallbackColor = palette.elevated),
                                                ) {
                                                    Text(
                                                        text = if (lyricsLoading) {
                                                            "Loading lyrics for ${track.title}..."
                                                        } else {
                                                            "No lyrics found for this track. Card showcases cover art and title."
                                                        },
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (lyricsLoading) palette.accent else palette.textSecondary,
                                                        modifier = Modifier.padding(12.dp),
                                                    )
                                                }
                                            } else {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = "Tap 1–5 lines (${selectedIndices.size}/5 selected) · ${allLines.size} lines",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = palette.textSecondary,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .clickable { photoLyricsExpanded = !photoLyricsExpanded }
                                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                                    ) {
                                                        Text(
                                                            text = if (photoLyricsExpanded) "Show Card" else "Expand",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = palette.accent,
                                                        )
                                                        Icon(
                                                            imageVector = if (photoLyricsExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                                                            contentDescription = null,
                                                            tint = palette.accent,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                    }
                                                }
                                                LazyColumn(
                                                    state = pickerListState,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    itemsIndexed(allLines, key = { idx, _ -> "sc_line_$idx" }) { idx, line ->
                                                        val picked = idx in selectedIndices
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .ferricGlassSurface(
                                                                    palette = palette,
                                                                    cornerRadius = 11.dp,
                                                                    accentGlow = if (picked) palette.accent else Color.Unspecified,
                                                                    fallbackColor = if (picked) palette.accent.copy(alpha = 0.22f) else palette.elevated,
                                                                )
                                                                .clickable {
                                                                    if (picked) {
                                                                        selectedIndices.remove(idx)
                                                                    } else if (selectedIndices.size < 5) {
                                                                        selectedIndices.add(idx)
                                                                    } else {
                                                                        onMessage("Maximum 5 lyric lines per card")
                                                                    }
                                                                },
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                            ) {
                                                                Text(
                                                                    text = line,
                                                                    style = MaterialTheme.typography.bodyMedium,
                                                                    color = palette.textPrimary,
                                                                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                                                                    modifier = Modifier.weight(1f),
                                                                )
                                                                if (picked) {
                                                                    Icon(
                                                                        imageVector = Icons.Rounded.Check,
                                                                        contentDescription = "Selected",
                                                                        tint = palette.accent,
                                                                        modifier = Modifier.size(17.dp),
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .verticalScroll(rememberScrollState()),
                                            verticalArrangement = Arrangement.spacedBy(7.dp),
                                        ) {
                                            sharedStyleAndBackdropControls()
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                SharePillOption(
                                                    label = if (photoShowPlayback) "Playback Bar On" else "Playback Bar Off",
                                                    selected = photoShowPlayback,
                                                    onClick = { photoShowPlayback = !photoShowPlayback },
                                                    modifier = Modifier.weight(1f),
                                                )
                                                SharePillOption(
                                                    label = if (centerAlignLyrics) "Lyrics: Center" else "Lyrics: Left",
                                                    selected = centerAlignLyrics,
                                                    onClick = { centerAlignLyrics = !centerAlignLyrics },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    sharedStyleAndBackdropControls()
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        ShareVideoLayout.entries.forEach { layoutOpt ->
                                            SharePillOption(
                                                label = layoutOpt.label,
                                                selected = videoLayout == layoutOpt,
                                                onClick = { videoLayout = layoutOpt },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }

                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "Clip Duration: ${videoDurationSec}s (${formatClipMmSs(videoStartMs)} – ${formatClipMmSs(videoStartMs + videoDurationSec * 1_000L)})",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = palette.textPrimary,
                                            )
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(
                                                    onClick = { if (videoDurationSec > 10) videoDurationSec -= 1 },
                                                    enabled = videoDurationSec > 10 && !exporting,
                                                    modifier = Modifier.size(28.dp),
                                                ) {
                                                    Icon(Icons.Rounded.Remove, contentDescription = "Decrease duration", tint = palette.accent, modifier = Modifier.size(16.dp))
                                                }
                                                Text(
                                                    text = "${videoDurationSec}s",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = palette.accent,
                                                )
                                                IconButton(
                                                    onClick = { if (videoDurationSec < 60) videoDurationSec += 1 },
                                                    enabled = videoDurationSec < 60 && !exporting,
                                                    modifier = Modifier.size(28.dp),
                                                ) {
                                                    Icon(Icons.Rounded.Add, contentDescription = "Increase duration", tint = palette.accent, modifier = Modifier.size(16.dp))
                                                }
                                            }
                                        }
                                        Slider(
                                            value = videoDurationSec.toFloat(),
                                            onValueChange = { v -> videoDurationSec = v.roundToInt().coerceIn(10, 60) },
                                            valueRange = 10f..60f,
                                            enabled = !exporting,
                                            colors = SliderDefaults.colors(
                                                thumbColor = palette.accent,
                                                activeTrackColor = palette.accent,
                                                inactiveTrackColor = palette.border,
                                            ),
                                            modifier = Modifier.height(24.dp),
                                        )
                                    }

                                    val totalSongMs = remember(track.durationMs, videoStartMs, videoDurationSec) {
                                        track.durationMs.toLong()
                                            .coerceAtLeast(videoStartMs + videoDurationSec * 1_000L)
                                            .coerceAtLeast(videoDurationSec * 1_000L + 15_000L)
                                    }
                                    ShareVideoTimelineScrubber(
                                        trackKey = track.id,
                                        totalDurationMs = totalSongMs,
                                        clipStartMs = videoStartMs,
                                        clipDurationMs = videoDurationSec * 1_000L,
                                        previewOffsetProvider = { videoPreviewOffsetMs },
                                        enabled = !exporting,
                                        cues = videoCues,
                                        isSyncedCues = isSyncedLyrics,
                                        onScrubStartMs = { nextStart ->
                                            videoStartMs = nextStart
                                            videoPreviewOffsetMs = 0L
                                        },
                                        onScrubFinished = {
                                            videoPreviewOffsetMs = 0L
                                            videoPreviewPlaying = true
                                        },
                                    )

                                    if (exporting) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = videoExportStage.ifBlank { "Encoding MP4 (${(videoExportProgress * 100f).roundToInt()}%)..." },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = palette.accent,
                                            )
                                            LinearProgressIndicator(
                                                progress = { videoExportProgress.coerceIn(0f, 1f) },
                                                color = palette.accent,
                                                trackColor = palette.border,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(CircleShape),
                                            )
                                        }
                                    }
                                }
                            }

                            // Bottom Action Buttons for Photo or Video
                            val onAccent = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
                            if (activeMode == ShareStudioMode.PHOTO) {
                                val performSavePng = {
                                    if (!exporting) {
                                        exporting = true
                                        scope.launch {
                                            val res = ShareCardRenderer.saveToGalleryPng(
                                                context = context,
                                                track = track,
                                                lyricLines = selectedLines,
                                                aspect = aspect,
                                                style = style,
                                                coverShade = state.coverShade,
                                                fontFamilyName = palette.fontFamilyName,
                                                editorialMode = palette.editorialMode,
                                                showWatermark = showWatermark,
                                                customBackgroundUri = customBackgroundUri,
                                                showPlayback = photoShowPlayback,
                                                positionMs = initialPositionMs,
                                                bgOffsetX = bgOffsetX,
                                                bgOffsetY = bgOffsetY,
                                                bgScale = bgScale,
                                                cardScale = cardScale,
                                                cardTiltXDeg = cardTiltXDeg,
                                                cardTiltYDeg = cardTiltYDeg,
                                                cardRotationDeg = cardRotationDeg,
                                                frameOverlay = frameOverlay,
                                                overlayIntensity = overlayIntensity,
                                                centerAlignLyrics = centerAlignLyrics,
                                            )
                                            exporting = false
                                            res.onSuccess { path -> onMessage("Saved card to $path") }
                                                .onFailure { err -> onMessage("Save failed: ${err.message}") }
                                        }
                                    }
                                }
                                val writeStorageLauncher = rememberLauncherForActivityResult(
                                    contract = ActivityResultContracts.RequestPermission(),
                                ) { granted ->
                                    if (granted) performSavePng() else onMessage("Storage permission needed on Android 9")
                                }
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
                                                performSavePng()
                                            }
                                        },
                                        enabled = !exporting,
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
                                            exporting = true
                                            scope.launch {
                                                val res = ShareCardRenderer.renderAndSharePng(
                                                    context = context,
                                                    track = track,
                                                    lyricLines = selectedLines,
                                                    aspect = aspect,
                                                    style = style,
                                                    coverShade = state.coverShade,
                                                    fontFamilyName = palette.fontFamilyName,
                                                    editorialMode = palette.editorialMode,
                                                    showWatermark = showWatermark,
                                                    customBackgroundUri = customBackgroundUri,
                                                    showPlayback = photoShowPlayback,
                                                    positionMs = initialPositionMs,
                                                    bgOffsetX = bgOffsetX,
                                                    bgOffsetY = bgOffsetY,
                                                    bgScale = bgScale,
                                                    cardScale = cardScale,
                                                    cardTiltXDeg = cardTiltXDeg,
                                                    cardTiltYDeg = cardTiltYDeg,
                                                    cardRotationDeg = cardRotationDeg,
                                                    frameOverlay = frameOverlay,
                                                    overlayIntensity = overlayIntensity,
                                                    centerAlignLyrics = centerAlignLyrics,
                                                )
                                                exporting = false
                                                res.onFailure { err -> onMessage("Share card failed: ${err.message}") }
                                            }
                                        },
                                        enabled = !exporting,
                                        shape = RoundedCornerShape(999.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = palette.accent,
                                            contentColor = onAccent,
                                        ),
                                        modifier = Modifier.weight(1.3f),
                                    ) {
                                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (exporting) "Rendering..." else "Share ${aspect.label}")
                                    }
                                }
                            } else {
                                suspend fun runVideoExport(shareAfterRender: Boolean) {
                                    videoPreviewPlaying = false
                                    releasePreviewPlayer()
                                    exporting = true
                                    videoExportProgress = 0.05f
                                    videoExportStage = "Preparing audio clip..."
                                    val clipKey = "${track.id}_${videoStartMs}_${videoDurationSec}_$previewReplayGainEnabled"
                                    val outDir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
                                    val audioTmp = File(outDir, "ferric_clip_audio_${System.currentTimeMillis()}.wav")
                                    try {
                                        val copiedPreview = if (preparedClipKey == clipKey) {
                                            withContext(Dispatchers.IO) {
                                                synchronized(previewFileLock) {
                                                    if (previewAudioFile.exists() && previewAudioFile.length() >= 44L) {
                                                        runCatching {
                                                            previewAudioFile.copyTo(audioTmp, overwrite = true)
                                                            true
                                                        }.getOrDefault(false)
                                                    } else {
                                                        false
                                                    }
                                                }
                                            }
                                        } else {
                                            false
                                        }
                                        val wavToMux = if (copiedPreview) {
                                            audioTmp
                                        } else {
                                            val audioRes = onExportAudioClipWav(
                                                track,
                                                videoStartMs,
                                                videoDurationSec * 1_000L,
                                                audioTmp.absolutePath,
                                            )
                                            if (audioRes.isFailure) {
                                                onMessage("Audio extract failed: ${audioRes.exceptionOrNull()?.message}")
                                                return
                                            }
                                            audioTmp
                                        }
                                        videoExportProgress = 0.25f
                                        videoExportStage = "Encoding ${videoDurationSec}s MP4 video..."
                                        if (shareAfterRender) {
                                            val res = ShareVideoRenderer.renderAndShareMp4(
                                                context = context,
                                                track = track,
                                                timedLines = indexedNonBlank,
                                                isSynced = isSyncedLyrics,
                                                lyricsOffsetMs = lyricsOffsetMs,
                                                startTimeMs = videoStartMs,
                                                durationSec = videoDurationSec,
                                                aspect = aspect,
                                                style = style,
                                                videoLayout = effectiveVideoLayout,
                                                coverShade = state.coverShade,
                                                fontFamilyName = palette.fontFamilyName,
                                                editorialMode = palette.editorialMode,
                                                showWatermark = showWatermark,
                                                customBackgroundUri = customBackgroundUri,
                                                audioWavFile = wavToMux,
                                                bgOffsetX = bgOffsetX,
                                                bgOffsetY = bgOffsetY,
                                                bgScale = bgScale,
                                                cardScale = cardScale,
                                                cardTiltXDeg = cardTiltXDeg,
                                                cardTiltYDeg = cardTiltYDeg,
                                                cardRotationDeg = cardRotationDeg,
                                                frameOverlay = frameOverlay,
                                                overlayIntensity = overlayIntensity,
                                                onProgress = { p ->
                                                    val next = 0.25f + p * 0.75f
                                                    mainHandler.post { if (exporting) videoExportProgress = next }
                                                },
                                            )
                                            res.onFailure { err -> onMessage("Share video failed: ${err.message}") }
                                        } else {
                                            val res = ShareVideoRenderer.saveToGalleryMp4(
                                                context = context,
                                                track = track,
                                                timedLines = indexedNonBlank,
                                                isSynced = isSyncedLyrics,
                                                lyricsOffsetMs = lyricsOffsetMs,
                                                startTimeMs = videoStartMs,
                                                durationSec = videoDurationSec,
                                                aspect = aspect,
                                                style = style,
                                                videoLayout = effectiveVideoLayout,
                                                coverShade = state.coverShade,
                                                fontFamilyName = palette.fontFamilyName,
                                                editorialMode = palette.editorialMode,
                                                showWatermark = showWatermark,
                                                customBackgroundUri = customBackgroundUri,
                                                audioWavFile = wavToMux,
                                                bgOffsetX = bgOffsetX,
                                                bgOffsetY = bgOffsetY,
                                                bgScale = bgScale,
                                                cardScale = cardScale,
                                                cardTiltXDeg = cardTiltXDeg,
                                                cardTiltYDeg = cardTiltYDeg,
                                                cardRotationDeg = cardRotationDeg,
                                                frameOverlay = frameOverlay,
                                                overlayIntensity = overlayIntensity,
                                                onProgress = { p ->
                                                    val next = 0.25f + p * 0.75f
                                                    mainHandler.post { if (exporting) videoExportProgress = next }
                                                },
                                            )
                                            res.onSuccess { path -> onMessage("Saved MP4 to $path") }
                                                .onFailure { err -> onMessage("Save MP4 failed: ${err.message}") }
                                        }
                                    } finally {
                                        runCatching { audioTmp.delete() }
                                        exporting = false
                                        videoExportProgress = 0f
                                        videoExportStage = ""
                                    }
                                }

                                val videoWriteStorageLauncher = rememberLauncherForActivityResult(
                                    contract = ActivityResultContracts.RequestPermission(),
                                ) { granted ->
                                    if (granted) scope.launch { runVideoExport(shareAfterRender = false) }
                                    else onMessage("Storage permission needed to save MP4 on Android 9")
                                }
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
                                                videoWriteStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                            } else {
                                                scope.launch { runVideoExport(shareAfterRender = false) }
                                            }
                                        },
                                        enabled = !exporting,
                                        border = BorderStroke(1.dp, palette.accent),
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Save MP4", color = palette.accent)
                                    }
                                    Button(
                                        onClick = {
                                            if (exporting) return@Button
                                            scope.launch { runVideoExport(shareAfterRender = true) }
                                        },
                                        enabled = !exporting,
                                        shape = RoundedCornerShape(999.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = palette.accent,
                                            contentColor = onAccent,
                                        ),
                                        modifier = Modifier.weight(1.3f),
                                    ) {
                                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (exporting) "Exporting..." else "Share MP4")
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
        }
    }
}

private fun formatClipMmSs(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

@Composable
private fun ShareVideoPlaybackChip(
    audioTag: String,
    durationSec: Int,
    playing: Boolean,
    offsetProvider: () -> Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displaySec by remember {
        derivedStateOf { (offsetProvider() / 1_000L).coerceAtLeast(0L) }
    }
    SharePillOption(
        label = "$audioTag · ${formatClipMmSs(displaySec * 1_000L)} / ${durationSec}s",
        selected = playing,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Precision horizontal waveform scrubber letting the user smoothly fine-scrub by second,
 * jump via +/-1s steppers, or snap directly to exact synced lyric lines.
 */
@Composable
private fun ShareVideoTimelineScrubber(
    trackKey: String,
    totalDurationMs: Long,
    clipStartMs: Long,
    clipDurationMs: Long,
    previewOffsetProvider: () -> Long,
    enabled: Boolean,
    cues: List<TimedLyricCue>,
    isSyncedCues: Boolean,
    onScrubStartMs: (Long) -> Unit,
    onScrubFinished: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val maxStartMs = (totalDurationMs - clipDurationMs).coerceAtLeast(1_000L)
    val clampedStart = clipStartMs.coerceIn(0L, maxStartMs)
    val bars = remember(trackKey) {
        val seed = trackKey.hashCode().toLong()
        FloatArray(64) { idx ->
            var x = seed xor ((idx + 1).toLong() * -7046029254386353131L)
            x = (x xor (x ushr 30)) * -4658895280553007687L
            x = x xor (x ushr 27)
            val rand = ((x ushr 32) and 0xFFFFL) / 65535f
            val phase = (seed and 0xFFL).toFloat() * 0.13f
            val wave = 0.50f + 0.34f * sin(idx * 0.42f + phase) + 0.16f * cos(idx * 0.91f)
            (0.24f + 0.72f * (rand * 0.55f + wave.coerceIn(0f, 1f) * 0.45f)).coerceIn(0.22f, 0.96f)
        }
    }
    val syncedList = remember(cues, isSyncedCues) {
        if (isSyncedCues) cues else emptyList()
    }
    val activeCueIdx = remember(syncedList, clampedStart) {
        if (syncedList.isEmpty()) {
            -1
        } else {
            ShareLyricsChoreographer.evaluateAt(syncedList, clampedStart).activeIdx
        }
    }
    val anchorLyric = remember(cues, syncedList, activeCueIdx, clampedStart) {
        if (activeCueIdx in syncedList.indices) {
            syncedList[activeCueIdx].text
        } else {
            cues.firstOrNull { it.timestampMs >= clampedStart }?.text
                ?: cues.lastOrNull { it.timestampMs <= clampedStart }?.text
        }
    }
    var showLyricStrip by remember(trackKey) { mutableStateOf(false) }
    val cueRowState = rememberLazyListState()
    LaunchedEffect(showLyricStrip, activeCueIdx) {
        if (showLyricStrip && activeCueIdx >= 0 && activeCueIdx < syncedList.size) {
            cueRowState.animateScrollToItem((activeCueIdx - 1).coerceAtLeast(0))
        }
    }

    val curStartRef by rememberUpdatedState(clampedStart)
    val curMaxStartRef by rememberUpdatedState(maxStartMs)
    val curClipDurRef by rememberUpdatedState(clipDurationMs)
    val curTotalDurRef by rememberUpdatedState(totalDurationMs)
    val onScrubRef by rememberUpdatedState(onScrubStartMs)
    val onDoneRef by rememberUpdatedState(onScrubFinished)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 14.dp,
                fallbackColor = palette.elevated.copy(alpha = 0.72f),
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "${formatClipMmSs(clampedStart)} – ${formatClipMmSs(clampedStart + clipDurationMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.accent,
                )
                Text(
                    text = "/ ${formatClipMmSs(totalDurationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScrubberStepChip(
                    label = "-1s",
                    enabled = enabled && clampedStart > 0L,
                    onClick = {
                        val next = (clampedStart - 1_000L).coerceIn(0L, maxStartMs)
                        onScrubStartMs(next)
                        onScrubFinished()
                    },
                )
                ScrubberStepChip(
                    label = "+1s",
                    enabled = enabled && clampedStart < maxStartMs,
                    onClick = {
                        val next = (clampedStart + 1_000L).coerceIn(0L, maxStartMs)
                        onScrubStartMs(next)
                        onScrubFinished()
                    },
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.30f))
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val totalDur = curTotalDurRef.toFloat().coerceAtLeast(1f)
                        val maxStart = curMaxStartRef
                        val halfWindowNorm = ((curClipDurRef * 0.5f) / totalDur).coerceIn(0f, 0.5f)
                        val winStartPx = (curStartRef / totalDur) * w
                        val winEndPx = ((curStartRef + curClipDurRef) / totalDur) * w
                        val grabbedWindow = down.position.x in (winStartPx - 24f)..(winEndPx + 24f)

                        var lastStart = if (grabbedWindow) {
                            curStartRef
                        } else {
                            ((down.position.x / w - halfWindowNorm) * totalDur)
                                .toLong()
                                .coerceIn(0L, maxStart)
                        }
                        if (!grabbedWindow && lastStart != curStartRef) {
                            onScrubRef(lastStart)
                        }
                        val dragSensitivity = if (grabbedWindow) 0.58f else 0.90f
                        var startX = down.position.x
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed) break
                            if (change.positionChanged()) {
                                val dx = change.position.x - startX
                                val candidate = (lastStart + ((dx / w) * totalDur * dragSensitivity).roundToInt().toLong())
                                    .coerceIn(0L, maxStart)
                                startX = change.position.x
                                if (candidate != lastStart) {
                                    lastStart = candidate
                                    onScrubRef(candidate)
                                }
                                change.consume()
                            }
                        }
                        onDoneRef()
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val totalDur = totalDurationMs.toFloat().coerceAtLeast(1f)
                val winStartFrac = (clampedStart.toFloat() / totalDur).coerceIn(0f, 1f)
                val winWidthFrac = (clipDurationMs.toFloat() / totalDur).coerceIn(0.06f, 1f)
                val winL = winStartFrac * w
                val winR = (winL + winWidthFrac * w).coerceAtMost(w)

                val step = w / bars.size.toFloat()
                val barW = (step * 0.54f).coerceAtLeast(2.2f)
                bars.forEachIndexed { idx, amp ->
                    val bx = idx * step + (step - barW) * 0.5f
                    val bh = (h * 0.66f * amp).coerceAtLeast(6f)
                    val by = (h - bh) * 0.5f
                    val inWin = bx >= winL && bx <= winR
                    drawRoundRect(
                        color = if (inWin) palette.accent else Color.White.copy(alpha = 0.30f),
                        topLeft = Offset(bx, by),
                        size = Size(barW, bh),
                        cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f),
                    )
                }

                // Subtle synced lyric cue dots along bottom rail
                if (syncedList.isNotEmpty()) {
                    syncedList.forEachIndexed { idx, cue ->
                        val cx = ((cue.timestampMs.toFloat() / totalDur).coerceIn(0f, 1f)) * w
                        val isCurrentAnchor = idx == activeCueIdx
                        drawCircle(
                            color = if (isCurrentAnchor) Color.White else palette.accent.copy(alpha = 0.52f),
                            radius = if (isCurrentAnchor) 3.6f else 2f,
                            center = Offset(cx, h - 4f),
                        )
                    }
                }

                // Highlighted window bracket with crisp vertical handles + live playhead
                drawRoundRect(
                    color = palette.accent.copy(alpha = 0.16f),
                    topLeft = Offset(winL, 2f),
                    size = Size((winR - winL).coerceAtLeast(8f), h - 4f),
                    cornerRadius = CornerRadius(12f, 12f),
                )
                drawRoundRect(
                    color = palette.accent,
                    topLeft = Offset(winL, 2f),
                    size = Size((winR - winL).coerceAtLeast(8f), h - 4f),
                    cornerRadius = CornerRadius(12f, 12f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f),
                )
                // Edge trim grabbers
                drawRoundRect(
                    color = palette.accent,
                    topLeft = Offset(winL, 6f),
                    size = Size(4f, h - 12f),
                    cornerRadius = CornerRadius(3f, 3f),
                )
                drawRoundRect(
                    color = palette.accent,
                    topLeft = Offset((winR - 4f).coerceAtLeast(winL), 6f),
                    size = Size(4f, h - 12f),
                    cornerRadius = CornerRadius(3f, 3f),
                )

                val previewFrac = (previewOffsetProvider().toFloat() / clipDurationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                val needleX = winL + (winR - winL) * previewFrac
                drawLine(
                    color = Color.White,
                    start = Offset(needleX, 4f),
                    end = Offset(needleX, h - 4f),
                    strokeWidth = 3f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
        }
        if (syncedList.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.08f),
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled && activeCueIdx > 0) {
                            val prev = syncedList.getOrNull((activeCueIdx - 1).coerceAtLeast(0)) ?: return@clickable
                            val next = prev.timestampMs.coerceIn(0L, maxStartMs)
                            onScrubStartMs(next)
                            onScrubFinished()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = "Previous lyric",
                            tint = if (activeCueIdx > 0) palette.textPrimary else palette.textSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .clickable(enabled = enabled) { showLyricStrip = !showLyricStrip }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = anchorLyric?.let { "\"$it\"" } ?: "Pick starting lyric",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (showLyricStrip) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Toggle lyric picker strip",
                        tint = palette.accent,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.08f),
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled && activeCueIdx < syncedList.lastIndex) {
                            val nextCue = syncedList.getOrNull((activeCueIdx + 1).coerceAtMost(syncedList.lastIndex))
                                ?: return@clickable
                            val next = nextCue.timestampMs.coerceIn(0L, maxStartMs)
                            onScrubStartMs(next)
                            onScrubFinished()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Next lyric",
                            tint = if (activeCueIdx < syncedList.lastIndex) palette.textPrimary else palette.textSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            AnimatedVisibility(visible = showLyricStrip) {
                LazyRow(
                    state = cueRowState,
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(syncedList, key = { idx, c -> "cue_jump_${idx}_${c.timestampMs}" }) { idx, cue ->
                        val active = idx == activeCueIdx
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (active) palette.accent else Color.White.copy(alpha = 0.08f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(enabled = enabled) {
                                    val next = cue.timestampMs.coerceIn(0L, maxStartMs)
                                    onScrubStartMs(next)
                                    onScrubFinished()
                                },
                        ) {
                            Text(
                                text = "${formatClipMmSs(cue.timestampMs)} · ${cue.text}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                color = if (active) {
                                    if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
                                } else {
                                    palette.textPrimary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .widthIn(max = 210.dp)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
        } else if (!anchorLyric.isNullOrBlank()) {
            Text(
                text = "Starts on: \"$anchorLyric\"",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ScrubberStepChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color.White.copy(alpha = if (enabled) 0.11f else 0.05f),
        border = BorderStroke(0.8.dp, palette.accent.copy(alpha = if (enabled) 0.55f else 0.20f)),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) palette.accent else palette.textSecondary.copy(alpha = 0.45f),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ShareVideoLiveLyricBody(
    cues: List<TimedLyricCue>,
    videoStartMs: Long,
    offsetProvider: () -> Long,
    glassTextShadow: Shadow?,
    showPlayerControls: Boolean,
    totalTrackDurMs: Long,
    videoPreviewPlaying: Boolean,
    cardScale: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val effScale = cardScale.coerceIn(0.65f, 1.05f)
    val videoFrame by remember(cues, videoStartMs, offsetProvider) {
        androidx.compose.runtime.derivedStateOf {
            ShareLyricsChoreographer.evaluateAt(cues, videoStartMs + offsetProvider())
        }
    }
    val activeIdx = videoFrame.activeIdx
    val t = videoFrame.transitionT
    val smoothT = (t * t * (3f - 2f * t)).coerceIn(0f, 1f)
    // Lock ONE font size & Bold layout across the entire clip so wrapping NEVER shifts or jitters mid-slide.
    val longestLen = remember(cues) { cues.maxOfOrNull { it.text.length } ?: 0 }
    val baseClipSp = when {
        longestLen > 105 -> if (showPlayerControls) 14.5f else 15.5f
        longestLen > 68 -> if (showPlayerControls) 16.5f else 18f
        else -> if (showPlayerControls) 18.5f else 20f
    }
    val clipBaseSize = (baseClipSp * effScale).coerceIn(9.5f, 22f).sp
    val visibleIndices = (-2..3).map { activeIdx + it }.filter { it in videoFrame.cues.indices }
    val density = LocalDensity.current
    val gapPx = with(density) { (11f * effScale).coerceIn(5f, 12f).dp.roundToPx() }
    val scalePivotX = if (showPlayerControls) 0.5f else 0f

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy((8f * effScale).coerceIn(4f, 9f).dp),
    ) {
        // Continuous teleprompter viewport: invariantly laid out text with GPU scale+opacity focus transitions
        SubcomposeLayout(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds(),
        ) { constraints ->
            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight
            val placeables = visibleIndices.mapIndexed { slotPos, cueIdx ->
                val rel = cueIdx - activeIdx
                val cueText = videoFrame.cues[cueIdx].text
                val emphasis = when (rel) {
                    0 -> smoothT
                    -1 -> 1f - smoothT
                    else -> 0f
                }.coerceIn(0f, 1f)
                val slotScale = 0.84f + 0.16f * emphasis
                val slotAlpha = (0.38f + 0.62f * emphasis).coerceIn(0.36f, 1f)
                val meas = subcompose("cue_$slotPos") {
                    Text(
                        text = cueText,
                        style = MaterialTheme.typography.titleMedium.copy(shadow = glassTextShadow),
                        fontSize = clipBaseSize,
                        lineHeight = (clipBaseSize.value + 3.5f * effScale).sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = if (showPlayerControls) TextAlign.Center else TextAlign.Start,
                        color = Color.White,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                scaleX = slotScale
                                scaleY = slotScale
                                alpha = slotAlpha
                                transformOrigin = TransformOrigin(scalePivotX, 0.5f)
                            },
                    )
                }.first().measure(constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = 0))
                cueIdx to meas
            }

            layout(maxW, maxH) {
                val activeSlot = placeables.indexOfFirst { it.first == activeIdx }.coerceAtLeast(0)
                val activeH = placeables.getOrNull(activeSlot)?.second?.height ?: 0
                val prevH = if (activeSlot > 0) placeables[activeSlot - 1].second.height else (activeH.coerceAtLeast(48))
                val slideDist = (prevH + activeH) * 0.5f + gapPx
                val scrollShift = ((1f - smoothT) * slideDist).roundToInt()

                val topY = IntArray(placeables.size)
                if (placeables.isNotEmpty()) {
                    topY[activeSlot] = (maxH - activeH) / 2 + scrollShift
                    for (k in activeSlot - 1 downTo 0) {
                        topY[k] = topY[k + 1] - placeables[k].second.height - gapPx
                    }
                    for (k in activeSlot + 1 until placeables.size) {
                        topY[k] = topY[k - 1] + placeables[k - 1].second.height + gapPx
                    }
                    for (k in placeables.indices) {
                        placeables[k].second.placeRelative(0, topY[k])
                    }
                }
            }
        }

        if (showPlayerControls) {
            ShareCardLivePlaybackFooter(
                videoStartMs = videoStartMs,
                offsetProvider = offsetProvider,
                totalDurationMs = totalTrackDurMs,
                isPlaying = videoPreviewPlaying,
                cardScale = effScale,
            )
        }
    }
}

@Composable
private fun ShareCardLivePlaybackFooter(
    videoStartMs: Long,
    offsetProvider: () -> Long,
    totalDurationMs: Long,
    isPlaying: Boolean,
    cardScale: Float,
) {
    val quantizedOffsetMs by remember(offsetProvider) {
        androidx.compose.runtime.derivedStateOf { (offsetProvider() / 100L) * 100L }
    }
    ShareCardPlaybackFooter(
        currentPosMs = videoStartMs + quantizedOffsetMs,
        totalDurationMs = totalDurationMs,
        isPlaying = isPlaying,
        cardScale = cardScale,
    )
}

@Composable
private fun ShareCardPlaybackFooter(
    currentPosMs: Long,
    totalDurationMs: Long,
    isPlaying: Boolean,
    cardScale: Float = 1f,
) {
    val s = cardScale.coerceIn(0.65f, 1.05f)
    val dur = totalDurationMs.coerceAtLeast(1_000L)
    val clamped = currentPosMs.coerceIn(0L, dur)
    val frac = (clamped.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    val barH = (4.5f * s).dp
    val dotSize = (9f * s).dp
    val volBarH = (3f * s).dp
    val volDotSize = (6f * s).dp
    Column(verticalArrangement = Arrangement.spacedBy((5f * s).coerceIn(2.5f, 6f).dp)) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val dotRadius = dotSize * 0.5f
            val dotX = (maxWidth * frac).coerceIn(dotRadius, (maxWidth - dotRadius).coerceAtLeast(dotRadius))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barH)
                    .align(Alignment.CenterStart)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.28f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(frac)
                        .height(barH)
                        .clip(CircleShape)
                        .background(Color.White),
                )
            }
            Box(
                modifier = Modifier
                    .offset(x = dotX - dotRadius)
                    .size(dotSize)
                    .align(Alignment.CenterStart)
                    .clip(CircleShape)
                    .background(Color.White),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatClipMmSs(clamped),
                style = MaterialTheme.typography.labelSmall,
                fontSize = (10.5f * s).coerceIn(7.5f, 11.5f).sp,
                color = Color.White.copy(alpha = 0.82f),
            )
            Text(
                text = "-${formatClipMmSs((dur - clamped).coerceAtLeast(0L))}",
                style = MaterialTheme.typography.labelSmall,
                fontSize = (10.5f * s).coerceIn(7.5f, 11.5f).sp,
                color = Color.White.copy(alpha = 0.82f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.FastRewind,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.90f),
                modifier = Modifier.size((22f * s).coerceIn(15f, 24f).dp),
            )
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size((27f * s).coerceIn(18f, 30f).dp),
            )
            Icon(
                imageVector = Icons.Rounded.FastForward,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.90f),
                modifier = Modifier.size((22f * s).coerceIn(15f, 24f).dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = (1f * s).dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((6f * s).dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeDown,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.78f),
                modifier = Modifier.size((13f * s).coerceIn(9f, 14f).dp),
            )
            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                val volFrac = 0.72f
                val vRadius = volDotSize * 0.5f
                val vDotX = (maxWidth * volFrac).coerceIn(vRadius, (maxWidth - vRadius).coerceAtLeast(vRadius))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(volBarH)
                        .align(Alignment.CenterStart)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(volFrac)
                            .height(volBarH)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.92f)),
                    )
                }
                Box(
                    modifier = Modifier
                        .offset(x = vDotX - vRadius)
                        .size(volDotSize)
                        .align(Alignment.CenterStart)
                        .clip(CircleShape)
                        .background(Color.White),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.78f),
                modifier = Modifier.size((13f * s).coerceIn(9f, 14f).dp),
            )
        }
    }
}

@Composable
private fun SharePillOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    if (selected) {
        val selectedContent = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = palette.accent,
            border = BorderStroke(1.dp, palette.accent),
            modifier = modifier
                .height(34.dp)
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onClick),
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = selectedContent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        Box(
            modifier = modifier
                .height(34.dp)
                .ferricGlassSurface(palette = palette, cornerRadius = 999.dp, fallbackColor = palette.elevated)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun clampBackdropOffsets(
    offsetX: Float,
    offsetY: Float,
    scale: Float,
    stageW: Float,
    stageH: Float,
    intrinsicSize: Size,
): Pair<Float, Float> {
    val bmpW = if (intrinsicSize.width.isFinite() && intrinsicSize.width > 1f) intrinsicSize.width else stageW
    val bmpH = if (intrinsicSize.height.isFinite() && intrinsicSize.height > 1f) intrinsicSize.height else stageH
    val coverScale = maxOf(stageW / bmpW.coerceAtLeast(1f), stageH / bmpH.coerceAtLeast(1f))
    val effScale = scale.coerceIn(1f, 2.8f)
    val maxOx = (((bmpW * coverScale * effScale) - stageW) * 0.5f / stageW.coerceAtLeast(1f)).coerceAtLeast(0f)
    val maxOy = (((bmpH * coverScale * effScale) - stageH) * 0.5f / stageH.coerceAtLeast(1f)).coerceAtLeast(0f)
    return offsetX.coerceIn(-maxOx, maxOx) to offsetY.coerceIn(-maxOy, maxOy)
}

internal fun Modifier.backdropPanZoomGesture(
    enabled: Boolean,
    stageWidthPx: Float,
    stageHeightPx: Float,
    intrinsicSize: Size,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    onTransform: (newOffsetX: Float, newOffsetY: Float, newScale: Float) -> Unit,
): Modifier = composed {
    if (!enabled) return@composed this
    val curScale by rememberUpdatedState(scale)
    val curOx by rememberUpdatedState(offsetX)
    val curOy by rememberUpdatedState(offsetY)
    val curIntrinsic by rememberUpdatedState(intrinsicSize)
    val curW by rememberUpdatedState(stageWidthPx)
    val curH by rememberUpdatedState(stageHeightPx)
    val curCallback by rememberUpdatedState(onTransform)

    pointerInput(enabled) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = true)
            var pastTouchSlop = false
            val touchSlop = viewConfiguration.touchSlop
            var zoomAccum = 1f
            var panAccum = Offset.Zero
            do {
                val event = awaitPointerEvent()
                val canceled = event.changes.any { it.isConsumed }
                if (!canceled) {
                    val zoomChange = event.calculateZoom()
                    val panChange = event.calculatePan()
                    if (!pastTouchSlop) {
                        zoomAccum *= zoomChange
                        panAccum += panChange
                        val centroidSize = event.calculateCentroidSize(useCurrent = false)
                        val zoomMotion = abs(1f - zoomAccum) * centroidSize
                        val panMotion = panAccum.getDistance()
                        if (zoomMotion > touchSlop || panMotion > touchSlop) {
                            pastTouchSlop = true
                        }
                    }
                    if (pastTouchSlop) {
                        val nextScale = (curScale * zoomChange).coerceIn(1f, 2.8f)
                        val rawOx = curOx + panChange.x / curW.coerceAtLeast(1f)
                        val rawOy = curOy + panChange.y / curH.coerceAtLeast(1f)
                        val (cx, cy) = clampBackdropOffsets(
                            offsetX = rawOx,
                            offsetY = rawOy,
                            scale = nextScale,
                            stageW = curW,
                            stageH = curH,
                            intrinsicSize = curIntrinsic,
                        )
                        curCallback(cx, cy, nextScale)
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                }
            } while (!canceled && event.changes.any { it.pressed })
        }
    }
}

@Composable
internal fun SharePannableBackdrop(
    model: Any,
    offsetX: Float,
    offsetY: Float,
    scale: Float,
    modifier: Modifier = Modifier,
    blurFraction: Float = 0f,
    onIntrinsicSizeKnown: (Size) -> Unit = {},
) {
    val context = LocalContext.current
    val legacyBlurBucket = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && blurFraction > 0.02f) {
        (blurFraction.coerceIn(0f, 1f) * 6f).roundToInt().coerceIn(1, 6) * 3
    } else {
        0
    }
    val request = remember(model, legacyBlurBucket) {
        ImageRequest.Builder(context)
            .data(if (model is String) dev.livelydesk.ferric.util.ArtworkUrls.forTarget(model, 1200) else model)
            .size(1080, 1920)
            .precision(Precision.INEXACT)
            .apply {
                if (legacyBlurBucket > 0) {
                    transformations(
                        dev.livelydesk.ferric.ui.theme.LegacyBlurTransformation(
                            radius = legacyBlurBucket,
                            saturation = 1.06f,
                            maxDim = 240,
                        ),
                    )
                }
            }
            .build()
    }
    val painter = rememberAsyncImagePainter(model = request)
    val intrinsic = painter.intrinsicSize
    LaunchedEffect(intrinsic) {
        if (intrinsic.width.isFinite() && intrinsic.width > 1f && intrinsic.height.isFinite() && intrinsic.height > 1f) {
            onIntrinsicSizeKnown(intrinsic)
        }
    }
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        val bmpW = if (intrinsic.width.isFinite() && intrinsic.width > 1f) intrinsic.width else size.width
        val bmpH = if (intrinsic.height.isFinite() && intrinsic.height > 1f) intrinsic.height else size.height
        val coverScale = maxOf(size.width / bmpW.coerceAtLeast(1f), size.height / bmpH.coerceAtLeast(1f))
        val drawW = bmpW * coverScale
        val drawH = bmpH * coverScale
        val effScale = scale.coerceIn(1f, 2.8f)
        val maxOx = (((drawW * effScale) - size.width) * 0.5f / size.width.coerceAtLeast(1f)).coerceAtLeast(0f)
        val maxOy = (((drawH * effScale) - size.height) * 0.5f / size.height.coerceAtLeast(1f)).coerceAtLeast(0f)
        val tx = offsetX.coerceIn(-maxOx, maxOx) * size.width
        val ty = offsetY.coerceIn(-maxOy, maxOy) * size.height
        withTransform({
            translate(left = tx, top = ty)
            scale(scaleX = effScale, scaleY = effScale, pivot = center)
            translate(left = (size.width - drawW) * 0.5f, top = (size.height - drawH) * 0.5f)
        }) {
            with(painter) {
                draw(Size(drawW, drawH))
            }
        }
    }
}
