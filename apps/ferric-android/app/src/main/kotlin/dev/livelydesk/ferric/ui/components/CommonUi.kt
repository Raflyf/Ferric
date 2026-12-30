package dev.livelydesk.ferric.ui.components

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import dev.livelydesk.ferric.BuildConfig
import dev.livelydesk.ferric.core.ApkInstallStatus
import dev.livelydesk.ferric.core.PlaybackProgress
import dev.livelydesk.ferric.core.PlaybackUiState
import dev.livelydesk.ferric.core.UpdateCheckOutcome
import dev.livelydesk.ferric.ui.theme.FERRIC_MOTION_MS
import dev.livelydesk.ferric.ui.theme.FerricAlertDialog
import dev.livelydesk.ferric.ui.theme.FerricDockSpring
import dev.livelydesk.ferric.ui.theme.FerricEaseOut
import dev.livelydesk.ferric.ui.theme.FerricLiquidMenu
import dev.livelydesk.ferric.ui.theme.FerricTapSpring
import dev.livelydesk.ferric.ui.theme.GlassTier
import dev.livelydesk.ferric.ui.theme.LocalBackdropState
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.blockUnderlyingTouches
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.ui.theme.ferricLiquidGlass
import dev.livelydesk.ferric.ui.theme.ferricPressableScale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow
import uniffi.ferric_mobile_ffi.FfiPlaylist
import uniffi.ferric_mobile_ffi.FfiTrack
import uniffi.ferric_mobile_ffi.FfiTrackSource

enum class FerricTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    SEARCH("Search", Icons.Rounded.Search),
    LIBRARY("Library", Icons.Rounded.LibraryMusic),
    YOU("You", Icons.Rounded.Person),
}

fun sourceBadgeLabel(source: FfiTrackSource): String = when (source) {
    FfiTrackSource.LOCAL -> "Local"
    FfiTrackSource.SPOTIFY -> "Spotify"
    FfiTrackSource.YOU_TUBE_MUSIC -> "YTM"
    FfiTrackSource.SUBSONIC -> "Subsonic"
    FfiTrackSource.P2P_HOME -> "Connect"
}

@Composable
fun ArtworkThumb(
    url: String?,
    size: Dp,
    cornerRadius: Dp = 10.dp,
    isActive: Boolean = false,
    modifier: Modifier = Modifier,
    decodeMaxPx: Int? = null,
) {
    val palette = LocalFerricPalette.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val targetPx = remember(size, density.density, decodeMaxPx) {
        val raw = with(density) { size.roundToPx().coerceIn(48, 860) }
        if (decodeMaxPx != null) raw.coerceAtMost(decodeMaxPx.coerceIn(48, 860)) else raw
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                if (isActive) {
                    palette.accent.copy(alpha = 0.20f)
                } else {
                    palette.elevated
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isActive) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = if (isActive) palette.accent else palette.textSecondary,
            modifier = Modifier.size((size.value * 0.42f).dp),
        )
        if (!url.isNullOrBlank()) {
            val disableCrossfade = size <= 180.dp
            val req = remember(url, targetPx, disableCrossfade) {
                ImageRequest.Builder(context)
                    .data(dev.livelydesk.ferric.util.ArtworkUrls.forTarget(url, targetPx))
                    .size(targetPx, targetPx)
                    .precision(Precision.INEXACT)
                    .apply { if (disableCrossfade) crossfade(false) }
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Returns `true` when [track] carries a clean public Spotify track ID or YouTube video ID
 * suitable for sharing. Local files and private Subsonic tracks return `false`.
 */
fun hasShareableTrackLink(track: FfiTrack): Boolean {
    fun isCleanUrlId(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return trimmed.isNotEmpty() &&
            trimmed.length <= 64 &&
            trimmed.all { (it.isLetterOrDigit() && it.code < 128) || it == '_' || it == '-' }
    }
    val sp = track.spotifyId?.trim()?.removePrefix("spotify:track:")
    val yt = track.youtubeVideoId?.trim()
    return isCleanUrlId(sp) || isCleanUrlId(yt)
}

/**
 * Clean borderless track row with subtle active tint, inline download
 * progress indicator, and full palette theming across Light, AMOLED, Obsidian, and Liquid Glass.
 */
@Composable
fun TrackRow(
    track: FfiTrack,
    isActive: Boolean,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onCopyLink: () -> Unit,
    onOpenArtist: () -> Unit,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    isOfflineDownloaded: Boolean = false,
    downloadPercent: Int? = null,
    onDownloadOffline: (() -> Unit)? = null,
    onDeleteOffline: (() -> Unit)? = null,
    compact: Boolean = false,
    showLikeButton: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    var menuExpanded by remember { mutableStateOf(false) }

    val solidRowFill = if (isActive) {
        androidx.compose.ui.graphics.lerp(palette.surface, palette.accent, if (palette.isLight) 0.14f else 0.20f)
    } else {
        palette.surface
    }
    val activeModifier = modifier
        .fillMaxWidth()
        .padding(vertical = 2.dp)
        .ferricGlassSurface(
            palette = palette,
            cornerRadius = if (compact) 14.dp else 16.dp,
            accentGlow = if (isActive) palette.accent else Color.Unspecified,
            fallbackColor = solidRowFill,
            borderColorOverride = if (!palette.isLiquidGlass && isActive) palette.accent.copy(alpha = 0.65f) else null,
        )

    Row(
        modifier = activeModifier
            .ferricPressableScale(0.975f)
            .clickable(onClick = onPlay)
            .padding(
                start = 8.dp,
                end = 4.dp,
                top = if (compact) 6.dp else 8.dp,
                bottom = if (compact) 6.dp else 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkThumb(
            url = track.thumbnailUrl,
            size = if (compact) 46.dp else 50.dp,
            cornerRadius = if (compact) 8.dp else 10.dp,
            isActive = isActive,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) palette.accent else palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (downloadPercent != null && downloadPercent in 0..99) {
                    CircularProgressIndicator(
                        progress = { (downloadPercent / 100f).coerceIn(0.05f, 1f) },
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.8.dp,
                        color = palette.accent,
                        trackColor = palette.border,
                    )
                } else if (isOfflineDownloaded) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Downloaded offline",
                        tint = palette.accent,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = buildString {
                        append(track.artist)
                        if (!compact) {
                            append(" · ")
                            append(sourceBadgeLabel(track.source))
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showLikeButton) {
            IconButton(
                onClick = onToggleLike,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = if (track.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (track.liked) "Unlike" else "Like",
                    tint = if (track.liked) palette.accent else palette.textSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        Box {
            var menuAnchorOffset by remember { mutableStateOf(Offset.Zero) }
            var menuAnchorSize by remember { mutableStateOf(IntSize.Zero) }
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier
                    .size(38.dp)
                    .onGloballyPositioned { coords ->
                        menuAnchorOffset = coords.positionInRoot()
                        menuAnchorSize = coords.size
                    },
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Track options",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
            val canShareLink = remember(track.id, track.spotifyId, track.youtubeVideoId) {
                hasShareableTrackLink(track)
            }
            FerricLiquidMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                anchorOffset = menuAnchorOffset,
                anchorSize = menuAnchorSize,
            ) {
                DropdownMenuItem(
                    text = { Text("Play Next", color = palette.textPrimary) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onPlayNext()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Add to Queue", color = palette.textPrimary) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onAddToQueue()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Add to Playlist", color = palette.textPrimary) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onAddToPlaylist()
                    },
                )
                DropdownMenuItem(
                    text = { Text("View Artist", color = palette.textPrimary) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onOpenArtist()
                    },
                )
                if (canShareLink) {
                    DropdownMenuItem(
                        text = { Text("Copy Share Link", color = palette.textPrimary) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(19.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onCopyLink()
                        },
                    )
                }
                if (!isOfflineDownloaded && onDownloadOffline != null) {
                    DropdownMenuItem(
                        text = { Text("Download Offline", color = palette.textPrimary) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(19.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDownloadOffline()
                        },
                    )
                }
                if (isOfflineDownloaded && onDeleteOffline != null) {
                    DropdownMenuItem(
                        text = { Text("Remove Offline Download", color = palette.accent) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(19.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDeleteOffline()
                        },
                    )
                }
                if (onRemoveFromPlaylist != null) {
                    DropdownMenuItem(
                        text = { Text("Remove from Playlist", color = palette.accent) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.RemoveCircleOutline,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(19.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onRemoveFromPlaylist()
                        },
                    )
                }
            }
        }
    }
}

/**
 * Floating optical Liquid Glass bottom dock combining a scroll-to-collapse morphing pill
 * bar with Ferric's gesture-enabled Mini-Player and Connect indicator.
 *
 * - Expanded state (top of page / scrolling up): Floating Glass Mini-Player capsule stacked cleanly
 *   above the 4-tab (`Home`, `Search`, `Library`, `You`) Liquid Glass Navigation Pill.
 * - Compact scrolled state (scrolling down): The 4-tab pill morphs smoothly into a single circular
 *   glass active-tab orb on the left beside the floating glass Mini-Player pill on the right,
 *   freeing maximum canvas space while artwork glides optically behind both capsules.
 */
@Composable
fun FloatingLiquidGlassDock(
    state: PlaybackUiState,
    progressFlow: StateFlow<PlaybackProgress>,
    activeTab: FerricTab,
    isDetailOpen: Boolean,
    isCollapsed: Boolean,
    onSelectTab: (FerricTab) -> Unit,
    onExpandDock: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onDismissStop: () -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onOpenConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasActiveTrack = !state.miniPlayerDismissed && (
        state.currentTrack != null ||
            (!state.connectState.isLocalActiveSpeaker && state.connectState.peers.any { it.connected })
        )
    // Collapse works uniformly across all tabs AND Detail / Radio Station screens with one unified curve.
    // Drive morph & visibility via Animatable read strictly in layout/draw phases so scrolling up/down
    // triggers ZERO Compose recompositions or BoxWithConstraints subcompositions across the dock!
    val compactMode = isCollapsed
    val morphAnim = remember { Animatable(if (compactMode) 1f else 0f) }
    val miniAnim = remember { Animatable(if (hasActiveTrack) 1f else 0f) }
    LaunchedEffect(compactMode) {
        morphAnim.animateTo(
            targetValue = if (compactMode) 1f else 0f,
            animationSpec = dev.livelydesk.ferric.ui.theme.FerricDockSpring,
        )
    }
    LaunchedEffect(hasActiveTrack) {
        miniAnim.animateTo(
            targetValue = if (hasActiveTrack) 1f else 0f,
            animationSpec = dev.livelydesk.ferric.ui.theme.FerricDockSpring,
        )
    }
    val showMini by remember { derivedStateOf { miniAnim.value > 0.01f } }
    val miniCompact by remember { derivedStateOf { morphAnim.value > 0.45f } }
    val isSettledExpanded by remember(compactMode) {
        derivedStateOf { !compactMode && morphAnim.value < 0.02f }
    }
    val morphProvider = remember(morphAnim) { { morphAnim.value } }
    val miniAlphaProvider = remember(miniAnim) { { miniAnim.value } }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .height(134.dp),
    ) {
        if (showMini) {
            FloatingMiniPlayerPill(
                state = state,
                progressFlow = progressFlow,
                compact = miniCompact,
                ledgeAlphaProvider = miniAlphaProvider,
                onTogglePlayPause = onTogglePlayPause,
                onNext = onNext,
                onPrev = onPrev,
                onDismissStop = onDismissStop,
                onToggleLike = onToggleLike,
                onOpenFullPlayer = onOpenFullPlayer,
                onOpenConnect = onOpenConnect,
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val morph = morphAnim.value
                        val miniVis = miniAnim.value
                        val slideT = ((morph - 0.12f) / 0.88f).coerceIn(0f, 1f)
                        val fullWPx = constraints.maxWidth
                        val dockHPx = constraints.maxHeight
                        val miniXPx = (68.dp.toPx() * slideT).roundToInt()
                        val miniBottomPx = (74.dp.toPx() * (1f - slideT)).roundToInt()
                        val hideOffsetYPx = (86.dp.toPx() * (1f - miniVis)).roundToInt()
                        val miniWPx = (fullWPx - miniXPx).coerceAtLeast(120.dp.roundToPx())
                        val placeable = measurable.measure(
                            Constraints.fixedWidth(miniWPx).copy(
                                minHeight = 0,
                                maxHeight = dockHPx,
                            ),
                        )
                        layout(fullWPx, dockHPx) {
                            val y = dockHPx - placeable.height - miniBottomPx + hideOffsetYPx
                            placeable.placeRelative(miniXPx, y)
                        }
                    },
            )
        }

        FloatingNavPill(
            activeTab = activeTab,
            isDetailOpen = isDetailOpen,
            compactMode = compactMode,
            isSettledExpanded = isSettledExpanded,
            morphProvider = morphProvider,
            onSelectTab = onSelectTab,
            onExpandDock = onExpandDock,
            modifier = Modifier
                .layout { measurable, constraints ->
                    val morph = morphAnim.value
                    val shrinkT = (morph * 1.25f).coerceIn(0f, 1f)
                    val fullWPx = constraints.maxWidth
                    val dockHPx = constraints.maxHeight
                    val minOrbPx = 58.dp.toPx()
                    val navWPx = (fullWPx + (minOrbPx - fullWPx) * shrinkT)
                        .roundToInt()
                        .coerceAtLeast(minOrbPx.roundToInt())
                    val navHPx = (64.dp.toPx() + (minOrbPx - 64.dp.toPx()) * morph)
                        .roundToInt()
                        .coerceAtLeast(minOrbPx.roundToInt())
                    val placeable = measurable.measure(Constraints.fixed(navWPx, navHPx))
                    layout(fullWPx, dockHPx) {
                        placeable.placeRelative(0, dockHPx - navHPx)
                    }
                }
                .reportSeasonalLedge("nav_pill", cornerRadius = 32.dp),
        )
    }
}

// Padded optical 3D convex magnifier lens + rim chromatic dispersion AGSL shader (Android 13+).
private const val NAV_MAGNIFIER_AGSL = """
uniform shader content;
uniform float2 bufferSize;
uniform float2 halfSize;
uniform float2 offset;
uniform float minHalf;
uniform float cornerRadius;
uniform float zoomPower;
uniform float rimWidth;
uniform float chromaAberration;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - (b - float2(r));
    return length(max(q, 0.0)) - r + min(max(q.x, q.y), 0.0);
}

float2 gradSdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - (b - float2(r));
    float2 s = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    if (q.x >= 0.0 || q.y >= 0.0) {
        return s * normalize(max(q, 0.0) + float2(1e-5));
    } else {
        float gx = step(q.y, q.x);
        return s * float2(gx, 1.0 - gx);
    }
}

half4 main(float2 coord) {
    float2 localCoord = coord + offset;
    float2 centered = localCoord - halfSize;
    float r = min(cornerRadius, minHalf);
    float sd = sdRoundedRect(centered, halfSize, r);

    float inward = clamp(-min(sd, 0.0) / max(rimWidth, 1.0), 0.0, 1.0);
    float domeFactor = 1.0 - inward;
    float2 normCenter = centered / max(halfSize, float2(1.0));

    float magPull = zoomPower * (0.68 + 0.32 * clamp(1.0 - dot(normCenter, normCenter), 0.0, 1.0));
    float2 grad = gradSdRoundedRect(centered, halfSize, min(r * 1.4, minHalf));
    float2 rimBend = grad * (domeFactor * domeFactor * rimWidth * 0.42);
    float2 safeMax = max(bufferSize - float2(0.5), float2(1.0));
    float2 samplePos = clamp(
        (halfSize + centered * (1.0 - magPull) + rimBend) - offset,
        float2(0.5),
        safeMax
    );

    float dispersion = chromaAberration * (0.28 + 0.72 * domeFactor);
    float2 chromaOffset = grad * (dispersion * 3.6);
    float2 redPos = clamp(samplePos + chromaOffset, float2(0.5), safeMax);
    float2 bluePos = clamp(samplePos - chromaOffset, float2(0.5), safeMax);

    half4 gCol = content.eval(samplePos);
    half4 rCol = content.eval(redPos);
    half4 bCol = content.eval(bluePos);
    return half4(rCol.r, gCol.g, bCol.b, gCol.a);
}
"""

private class NavMagnifierDrawCache {
    val path = Path()
    var lastBlurPx = Float.NaN
    var cachedBlurEffect: androidx.compose.ui.graphics.RenderEffect? = null

    var hasBgLayer = false
    var lastBgVersion = -1L
    var lastBgBufW = -1
    var lastBgBufH = -1
    var lastBgTx = Float.NaN
    var lastBgTy = Float.NaN
    var lastBgBlurPx = Float.NaN
    var lastCanvasArgb = 0

    var lastLensBufW = -1
    var lastLensBufH = -1
    var lastLensHalfW = Float.NaN
    var lastLensHalfH = Float.NaN
    var lastLensPadF = Float.NaN
    var lastLensRadius = Float.NaN
    var lastLensZoom = Float.NaN
    var lastLensRim = Float.NaN
    var lastLensChroma = Float.NaN
    var cachedLensEffect: androidx.compose.ui.graphics.RenderEffect? = null
}

@Composable
private fun FloatingNavPill(
    activeTab: FerricTab,
    isDetailOpen: Boolean,
    compactMode: Boolean,
    isSettledExpanded: Boolean,
    morphProvider: () -> Float,
    onSelectTab: (FerricTab) -> Unit,
    onExpandDock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    val backdrop = LocalBackdropState.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val currentOnSelectTab by rememberUpdatedState(onSelectTab)
    val currentOnExpandDock by rememberUpdatedState(onExpandDock)
    val isCompactNow by rememberUpdatedState(compactMode)
    val currentMorphProvider by rememberUpdatedState(morphProvider)
    val tabs = FerricTab.entries

    val pillContentLayer = rememberGraphicsLayer()
    val magnifierBgLayer = rememberGraphicsLayer()
    val magnifierGlassLayer = rememberGraphicsLayer()
    val drawCache = remember { NavMagnifierDrawCache() }
    var barRootOffset by remember { mutableStateOf(Offset.Zero) }
    var barHeightPx by remember { mutableIntStateOf(0) }
    var expandedWidthPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var rawDragX by remember { mutableFloatStateOf(0f) }

    val magnifierShader: Any? = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            NavMagnifierApi33Bridge.createShader()
        } else {
            null
        }
    }
    val specularBrush = remember(palette.isLight) {
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = if (palette.isLight) 0.46f else 0.34f),
            0.28f to Color.White.copy(alpha = 0.06f),
            0.72f to Color.Transparent,
            1.0f to Color(0xFFD6E6FF).copy(alpha = 0.18f),
        )
    }
    val prismRimBrush = remember {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.92f),
                Color(0xFFBCE6FF).copy(alpha = 0.42f),
                Color.White.copy(alpha = 0.28f),
                Color(0xFFFFD8EC).copy(alpha = 0.48f),
                Color.White.copy(alpha = 0.80f),
            ),
        )
    }

    LaunchedEffect(compactMode) {
        if (compactMode) {
            isDragging = false
        }
    }

    val selectedIndex = tabs.indexOf(activeTab).coerceIn(0, tabs.lastIndex)
    val slotWidthPx = if (expandedWidthPx > 0) expandedWidthPx / tabs.size.toFloat() else 0f
    val targetCenterPx = if (isDragging && slotWidthPx > 0f) {
        rawDragX.coerceIn(slotWidthPx * 0.42f, expandedWidthPx - slotWidthPx * 0.42f)
    } else {
        (selectedIndex + 0.5f) * slotWidthPx
    }

    val animatedCenterPx by animateFloatAsState(
        targetValue = targetCenterPx,
        animationSpec = if (isDragging) {
            tween(durationMillis = 36)
        } else {
            spring(dampingRatio = 0.76f, stiffness = 280f)
        },
        label = "nav_lens_center",
    )
    val dragFocus by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 320f),
        label = "nav_drag_focus",
    )

    val hoveredIndex = if (isDragging && slotWidthPx > 0f) {
        (rawDragX / slotWidthPx).toInt().coerceIn(0, tabs.lastIndex)
    } else {
        selectedIndex
    }

    val restPillBg = if (palette.isLight) {
        Color.Black.copy(alpha = 0.08f)
    } else if (palette.isLiquidGlass) {
        Color.White.copy(alpha = 0.22f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    val glassRadius = 32.dp
    val glassShape = remember { RoundedCornerShape(32.dp) }
    val showExpandedTabs by remember(morphProvider) { derivedStateOf { morphProvider() < 0.48f } }
    val showCompactIcon by remember(morphProvider) { derivedStateOf { morphProvider() > 0.34f } }
    val magnifierActive = isSettledExpanded && dragFocus > 0.02f && slotWidthPx > 0f && barHeightPx > 0
    val idleLensActive = palette.isLiquidGlass && isSettledExpanded && slotWidthPx > 0f && barHeightPx > 0 && !isDetailOpen
    val lensActive = magnifierActive || idleLensActive

    Box(
        modifier = modifier
            .onGloballyPositioned { coords -> barRootOffset = coords.positionInRoot() }
            .onSizeChanged {
                barHeightPx = it.height
                if (isSettledExpanded && it.width > 0) {
                    expandedWidthPx = it.width
                } else if (expandedWidthPx == 0 && it.width > 0) {
                    expandedWidthPx = it.width
                }
            }
            .pointerInput(tabs.size) {
                awaitEachGesture {
                    try {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (isCompactNow || currentMorphProvider() > 0.55f) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed || event.changes.none { it.pressed }) {
                                    if (change != null &&
                                        change.position.x in 0f..size.width.toFloat() &&
                                        change.position.y in 0f..size.height.toFloat()
                                    ) {
                                        change.consume()
                                        currentOnExpandDock()
                                    }
                                    break
                                }
                            }
                            return@awaitEachGesture
                        }

                        val touchSlop = viewConfiguration.touchSlop
                        val startX = down.position.x
                        val downTime = down.uptimeMillis
                        var dragged = false
                        var lastEmittedIdx = -1
                        rawDragX = startX

                        while (true) {
                            val event = if (!dragged) {
                                withTimeoutOrNull(110L) { awaitPointerEvent() }
                            } else {
                                awaitPointerEvent()
                            }
                            if (event == null) {
                                dragged = true
                                isDragging = true
                                rawDragX = startX
                                val w = expandedWidthPx.toFloat().coerceAtLeast(size.width.toFloat()).coerceAtLeast(1f)
                                val idx = ((startX / w) * tabs.size)
                                    .toInt()
                                    .coerceIn(0, tabs.lastIndex)
                                lastEmittedIdx = idx
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnSelectTab(tabs[idx])
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed || event.changes.none { it.pressed }) {
                                isDragging = false
                                if (change != null && !change.pressed && event.changes.size <= 1) {
                                    val w = expandedWidthPx.toFloat().coerceAtLeast(size.width.toFloat()).coerceAtLeast(1f)
                                    val idx = ((change.position.x / w) * tabs.size)
                                        .toInt()
                                        .coerceIn(0, tabs.lastIndex)
                                    change.consume()
                                    currentOnSelectTab(tabs[idx])
                                }
                                break
                            }

                            if (event.changes.count { it.pressed } > 1) {
                                isDragging = false
                                break
                            }

                            val movedDist = abs(change.position.x - startX)
                            val heldLong = (change.uptimeMillis - downTime) > 105L
                            val w = expandedWidthPx.toFloat().coerceAtLeast(size.width.toFloat()).coerceAtLeast(1f)
                            if (!dragged && (movedDist > touchSlop * 0.6f || heldLong)) {
                                dragged = true
                                isDragging = true
                                val idx = ((change.position.x / w) * tabs.size)
                                    .toInt()
                                    .coerceIn(0, tabs.lastIndex)
                                lastEmittedIdx = idx
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnSelectTab(tabs[idx])
                            }
                            if (dragged) {
                                change.consume()
                                rawDragX = change.position.x
                                val idx = ((change.position.x / w) * tabs.size)
                                    .toInt()
                                    .coerceIn(0, tabs.lastIndex)
                                if (idx != lastEmittedIdx) {
                                    lastEmittedIdx = idx
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnSelectTab(tabs[idx])
                                }
                            }
                        }
                    } finally {
                        isDragging = false
                    }
                }
            },
    ) {
        // Optical Liquid Glass nav capsule (unified edge-to-center frost + tidy symmetrical lens)
        Box(
            modifier = Modifier
                .matchParentSize()
                .shadow(
                    elevation = 10.dp,
                    shape = glassShape,
                    ambientColor = Color.Black.copy(alpha = 0.22f),
                    spotColor = Color.Black.copy(alpha = 0.30f),
                )
                .ferricLiquidGlass(
                    cornerRadius = glassRadius,
                    blurRadius = 2.4.dp,
                    refractionHeight = 22.dp,
                    refractionAmount = 20.dp,
                    chromaticDispersion = 0.78f,
                    saturation = 1.16f,
                    veilScale = 0.34f,
                    tier = GlassTier.HERO_LENS,
                    alwaysGlass = palette.isLiquidGlass,
                ),
        )

        val glassTextShadow = if (palette.isLiquidGlass && !palette.isLight) {
            Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 1f), blurRadius = 4f)
        } else {
            null
        }

        // Render lightweight rest bubble when non-Liquid-Glass OR while actively morphing
        // (avoids 3 extra GPU FBO passes during scroll collapse/expand!).
        if (!idleLensActive && slotWidthPx > 0f && (!isDetailOpen || isDragging) && dragFocus < 0.96f) {
            val restBubbleW = with(density) { (slotWidthPx * 0.92f).toDp() }
            val halfBubblePx = slotWidthPx * 0.46f
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(restBubbleW)
                    .height(54.dp)
                    .graphicsLayer {
                        val ea = (1f - morphProvider() * 2.15f).coerceIn(0f, 1f)
                        translationX = animatedCenterPx - halfBubblePx
                        alpha = (ea * (1f - dragFocus * 1.15f)).coerceIn(0f, 1f)
                    }
                    .clip(RoundedCornerShape(27.dp))
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = if (palette.isLight) 0.74f else 0.22f),
                            0.45f to restPillBg.copy(alpha = if (palette.isLight) 0.44f else 0.08f),
                            1.0f to (if (palette.isLight) Color.White.copy(alpha = 0.36f) else Color.White.copy(alpha = 0.13f)),
                        ),
                    )
                    .border(
                        width = 0.85.dp,
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (palette.isLight) 0.88f else 0.48f),
                                Color.White.copy(alpha = 0.12f),
                                Color.White.copy(alpha = if (palette.isLight) 0.42f else 0.28f),
                            ),
                        ),
                        shape = RoundedCornerShape(27.dp),
                    ),
            )
        }

        // Record crystal tab items ONLY when settled optical dome lens is active (zero FBOs during morph).
        // Lock Row width via requiredWidth so 4 tab labels NEVER reflow/re-measure while pill shrinks!
        if (showExpandedTabs) {
            val fixedRowW = if (expandedWidthPx > 0) with(density) { expandedWidthPx.toDp() } else Dp.Unspecified
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(glassShape)
                    .graphicsLayer { alpha = (1f - morphProvider() * 2.15f).coerceIn(0f, 1f) }
                    .drawWithContent {
                        if (lensActive) {
                            pillContentLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(pillContentLayer)
                        } else {
                            drawContent()
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = (if (fixedRowW != Dp.Unspecified) Modifier.requiredWidth(fixedRowW) else Modifier.fillMaxWidth())
                        .fillMaxHeight()
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { idx, tab ->
                        val activeSlot = (if (isDragging) hoveredIndex else selectedIndex) == idx
                        val selected = activeSlot && (!isDetailOpen || isDragging)
                        val iconScale by animateFloatAsState(
                            targetValue = when {
                                isDragging && activeSlot -> 1.09f
                                selected -> 1.04f
                                else -> 1.0f
                            },
                            animationSpec = FerricTapSpring,
                            label = "nav_tab_scale",
                        )
                        val contentColor by animateColorAsState(
                            targetValue = when {
                                selected && palette.isLiquidGlass && !palette.isLight -> Color.White
                                selected -> palette.accent
                                palette.isLiquidGlass && !palette.isLight -> Color(0xFFD6DFEE)
                                else -> palette.textSecondary
                            },
                            animationSpec = tween(durationMillis = FERRIC_MOTION_MS, easing = FerricEaseOut),
                            label = "nav_tab_color",
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = contentColor,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall.copy(shadow = glassTextShadow),
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = contentColor,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        // Optical 3D convex glass lens: gently domed at rest for Liquid Glass, expanding during hold & slide.
            if (lensActive) {
                val lensWidthDp = with(density) { (slotWidthPx * (0.92f + 0.16f * dragFocus)).toDp() }
                val lensHeightDp = lerp(54.dp, 74.dp, dragFocus)
                val lensShape = RoundedCornerShape(999.dp)
                val lensOffsetPx = with(density) { (animatedCenterPx - lensWidthDp.toPx() * 0.5f).roundToInt() }
                val lensScale = if (idleLensActive) 1f else (0.92f + 0.08f * dragFocus)
                val lensElevationDp = if (idleLensActive) (4f + 10f * dragFocus).dp else (14f * dragFocus).dp
                val sheenAlpha = if (idleLensActive) (0.68f + 0.32f * dragFocus) else dragFocus
                val rimAlpha = if (idleLensActive) (0.72f + 0.28f * dragFocus) else dragFocus

                Canvas(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset { IntOffset(x = lensOffsetPx, y = 0) }
                        .width(lensWidthDp)
                        .height(lensHeightDp)
                        .graphicsLayer {
                            val ea = (1f - morphProvider() * 2.15f).coerceIn(0f, 1f)
                            alpha = if (idleLensActive) ea else (ea * (dragFocus * 1.6f)).coerceIn(0f, 1f)
                            scaleX = lensScale
                            scaleY = lensScale
                        }
                        .shadow(
                            elevation = lensElevationDp,
                            shape = lensShape,
                            ambientColor = Color.Black.copy(alpha = 0.45f),
                            spotColor = Color.Black.copy(alpha = 0.55f),
                        ),
                ) {
                    val w = size.width
                    val h = size.height
                    if (w < 2f || h < 2f) return@Canvas
                    val radiusPx = min(w, h) * 0.5f
                    val lensLeftInBar = animatedCenterPx - w * 0.5f
                    val lensTopInBar = barHeightPx * 0.5f - h * 0.5f
                    val barDx = barRootOffset.x - (backdrop?.rootOffset?.x ?: 0f)
                    val barDy = barRootOffset.y - (backdrop?.rootOffset?.y ?: 0f)
                    val path = drawCache.path
                    path.rewind()
                    path.addRoundRect(
                        RoundRect(
                            rect = androidx.compose.ui.geometry.Rect(Offset.Zero, size),
                            cornerRadius = CornerRadius(radiusPx, radiusPx),
                        ),
                    )

                    val bg = backdrop?.takeIf { it.hasRecorded && !it.isRecordingSource }
                    val blurPx = 10.dp.toPx().coerceIn(4f, 48f)
                    val cachedBlurEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        if (drawCache.cachedBlurEffect == null || abs(drawCache.lastBlurPx - blurPx) > 0.35f) {
                            drawCache.lastBlurPx = blurPx
                            drawCache.cachedBlurEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                NavMagnifierApi33Bridge.createBlurEffect(blurPx)
                            } else {
                                NavMagnifierApi31Bridge.createBlurEffect(blurPx)
                            }
                        }
                        drawCache.cachedBlurEffect
                    } else {
                        null
                    }
                    val veilColor = if (palette.isLight) {
                        Color.White.copy(alpha = 0.34f)
                    } else {
                        Color(0xFF101216).copy(alpha = 0.24f)
                    }

                    clipPath(path) {
                        val shader = magnifierShader
                        val renderedOptical = if (
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            shader != null &&
                            cachedBlurEffect != null
                        ) {
                            val padPx = ceil(20.dp.toPx().toDouble()).toInt().coerceIn(8, 56)
                            val padF = padPx.toFloat()
                            val bufW = (w.roundToInt().coerceAtLeast(1) + 2 * padPx)
                            val bufH = (h.roundToInt().coerceAtLeast(1) + 2 * padPx)
                            val bufSize = IntSize(bufW, bufH)

                            // CRITICAL: Record magnifierBgLayer BEFORE magnifierGlassLayer.record (never nest
                            // LayoutNodeDrawScope.record calls — nested record() overflows CanvasDrawScope stack).
                            if (bg != null) {
                                val bgTx = padF - (barDx + lensLeftInBar)
                                val bgTy = padF - (barDy + lensTopInBar)
                                val canvasArgb = palette.canvas.toArgb()
                                val bgDirty = !drawCache.hasBgLayer ||
                                    drawCache.lastBgVersion != bg.version ||
                                    drawCache.lastBgBufW != bufW ||
                                    drawCache.lastBgBufH != bufH ||
                                    abs(drawCache.lastBgTx - bgTx) > 0.25f ||
                                    abs(drawCache.lastBgTy - bgTy) > 0.25f ||
                                    abs(drawCache.lastBgBlurPx - blurPx) > 0.35f ||
                                    drawCache.lastCanvasArgb != canvasArgb
                                if (bgDirty) {
                                    magnifierBgLayer.clip = true
                                    magnifierBgLayer.renderEffect = cachedBlurEffect
                                    magnifierBgLayer.record(size = bufSize) {
                                        drawRect(palette.canvas)
                                        translate(left = bgTx, top = bgTy) {
                                            drawLayer(bg.graphicsLayer)
                                        }
                                    }
                                    drawCache.hasBgLayer = true
                                    drawCache.lastBgVersion = bg.version
                                    drawCache.lastBgBufW = bufW
                                    drawCache.lastBgBufH = bufH
                                    drawCache.lastBgTx = bgTx
                                    drawCache.lastBgTy = bgTy
                                    drawCache.lastBgBlurPx = blurPx
                                    drawCache.lastCanvasArgb = canvasArgb
                                }
                            } else {
                                drawCache.hasBgLayer = false
                            }

                            val halfW = w * 0.5f
                            val halfH = h * 0.5f
                            val zoomPower = if (idleLensActive) (0.085f + 0.095f * dragFocus) else (0.18f * dragFocus)
                            val rimPx = 18.dp.toPx()
                            val chromaAberration = 0f
                            val lensDirty = drawCache.cachedLensEffect == null ||
                                drawCache.lastLensBufW != bufW ||
                                drawCache.lastLensBufH != bufH ||
                                abs(drawCache.lastLensHalfW - halfW) > 0.25f ||
                                abs(drawCache.lastLensHalfH - halfH) > 0.25f ||
                                abs(drawCache.lastLensPadF - padF) > 0.25f ||
                                abs(drawCache.lastLensRadius - radiusPx) > 0.25f ||
                                abs(drawCache.lastLensZoom - zoomPower) > 1e-4f ||
                                abs(drawCache.lastLensRim - rimPx) > 0.25f ||
                                abs(drawCache.lastLensChroma - chromaAberration) > 1e-4f
                            if (lensDirty) {
                                val created = NavMagnifierApi33Bridge.createLensEffect(
                                    shaderObj = shader,
                                    bufW = bufW.toFloat(),
                                    bufH = bufH.toFloat(),
                                    halfW = halfW,
                                    halfH = halfH,
                                    offsetPx = -padF,
                                    radiusPx = radiusPx,
                                    zoomPower = zoomPower,
                                    rimWidth = rimPx,
                                    chromaAberration = chromaAberration,
                                )
                                drawCache.cachedLensEffect = created
                                if (created != null) {
                                    drawCache.lastLensBufW = bufW
                                    drawCache.lastLensBufH = bufH
                                    drawCache.lastLensHalfW = halfW
                                    drawCache.lastLensHalfH = halfH
                                    drawCache.lastLensPadF = padF
                                    drawCache.lastLensRadius = radiusPx
                                    drawCache.lastLensZoom = zoomPower
                                    drawCache.lastLensRim = rimPx
                                    drawCache.lastLensChroma = chromaAberration
                                }
                            }
                            val shaderEffect = drawCache.cachedLensEffect
                            if (shaderEffect != null) {
                                magnifierGlassLayer.clip = true
                                magnifierGlassLayer.renderEffect = shaderEffect
                                magnifierGlassLayer.record(size = bufSize) {
                                    drawRect(palette.canvas)
                                    if (bg != null) {
                                        drawLayer(magnifierBgLayer)
                                        drawRect(veilColor)
                                    } else {
                                        drawRect(palette.surface.copy(alpha = 0.68f))
                                    }
                                    translate(left = padF - lensLeftInBar, top = padF - lensTopInBar) {
                                        drawLayer(pillContentLayer)
                                    }
                                }
                                translate(left = -padF, top = -padF) {
                                    drawLayer(magnifierGlassLayer)
                                }
                                true
                            } else {
                                false
                            }
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cachedBlurEffect != null) {
                            // Android 12 (API 31-32): real RenderEffect blur + convex lens zoom without RuntimeShader.
                            val zoom = if (idleLensActive) (1.06f + 0.08f * dragFocus) else (1f + 0.14f * dragFocus)
                            if (bg != null) {
                                val bufSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1))
                                magnifierBgLayer.clip = true
                                if (Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2) {
                                    magnifierBgLayer.renderEffect = null
                                }
                                magnifierBgLayer.renderEffect = cachedBlurEffect
                                magnifierBgLayer.record(size = bufSize) {
                                    drawRect(palette.canvas)
                                    translate(
                                        left = -(barDx + lensLeftInBar),
                                        top = -(barDy + lensTopInBar),
                                    ) {
                                        drawLayer(bg.graphicsLayer)
                                    }
                                }
                                scale(
                                    scaleX = zoom,
                                    scaleY = zoom,
                                    pivot = Offset(w * 0.5f, h * 0.5f),
                                ) {
                                    drawLayer(magnifierBgLayer)
                                }
                                drawRect(veilColor)
                            } else {
                                drawRect(palette.surface.copy(alpha = 0.72f))
                            }
                            translate(left = -lensLeftInBar, top = -lensTopInBar) {
                                scale(
                                    scaleX = zoom,
                                    scaleY = zoom,
                                    pivot = Offset(animatedCenterPx, barHeightPx * 0.5f),
                                ) {
                                    drawLayer(pillContentLayer)
                                }
                            }
                            true
                        } else {
                            // Android 9-11 (API 28-30): sample real downscaled LegacyFrostBlur bitmap under lens.
                            val legacyImg = backdrop?.legacyBlurredBitmap
                            val zoom = if (idleLensActive) (1.05f + 0.07f * dragFocus) else (1f + 0.12f * dragFocus)
                            if (legacyImg != null &&
                                backdrop.contentSize.width >= 4 &&
                                backdrop.contentSize.height >= 4
                            ) {
                                val bgW = backdrop.contentSize.width.toFloat().coerceAtLeast(1f)
                                val bgH = backdrop.contentSize.height.toFloat().coerceAtLeast(1f)
                                val imgW = legacyImg.width.coerceAtLeast(1)
                                val imgH = legacyImg.height.coerceAtLeast(1)
                                val cropW = (w / zoom).coerceAtLeast(1f)
                                val cropH = (h / zoom).coerceAtLeast(1f)
                                val centerBgX = barDx + animatedCenterPx
                                val centerBgY = barDy + barHeightPx * 0.5f
                                val srcX = ((centerBgX - cropW * 0.5f) * imgW / bgW)
                                    .roundToInt()
                                    .coerceIn(0, imgW - 1)
                                val srcY = ((centerBgY - cropH * 0.5f) * imgH / bgH)
                                    .roundToInt()
                                    .coerceIn(0, imgH - 1)
                                val srcW = (cropW * imgW / bgW).roundToInt().coerceIn(1, imgW - srcX)
                                val srcH = (cropH * imgH / bgH).roundToInt().coerceIn(1, imgH - srcY)
                                drawImage(
                                    image = legacyImg,
                                    srcOffset = IntOffset(srcX, srcY),
                                    srcSize = IntSize(srcW, srcH),
                                    dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                                    filterQuality = FilterQuality.Medium,
                                )
                                drawRect(veilColor)
                            } else {
                                drawRect(
                                    color = if (palette.isLight) {
                                        Color(0xFFF6F1E6).copy(alpha = 0.88f)
                                    } else {
                                        androidx.compose.ui.graphics.lerp(
                                            Color(0xFF141824),
                                            palette.glassTint,
                                            0.34f,
                                        ).copy(alpha = 0.88f)
                                    },
                                )
                            }
                            translate(left = -lensLeftInBar, top = -lensTopInBar) {
                                scale(
                                    scaleX = zoom,
                                    scaleY = zoom,
                                    pivot = Offset(animatedCenterPx, barHeightPx * 0.5f),
                                ) {
                                    drawLayer(pillContentLayer)
                                }
                            }
                            true
                        }
                        if (!renderedOptical) {
                            drawRect(palette.surface.copy(alpha = 0.84f))
                        }

                        // Specular curved water-droplet sheen + inner prism rim highlight
                        drawRect(brush = specularBrush, alpha = sheenAlpha)
                    }

                    val strokePx = 1.6.dp.toPx()
                    val halfStroke = strokePx * 0.5f
                    drawRoundRect(
                        brush = prismRimBrush,
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size((w - strokePx).coerceAtLeast(0f), (h - strokePx).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius((radiusPx - halfStroke).coerceAtLeast(0f)),
                        alpha = rimAlpha,
                        style = Stroke(width = strokePx),
                    )
                }
            }

        if (showCompactIcon) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val ca = ((morphProvider() - 0.35f) / 0.50f).coerceIn(0f, 1f)
                        alpha = ca
                        val s = 0.72f + 0.28f * ca
                        scaleX = s
                        scaleY = s
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = activeTab.icon,
                    contentDescription = "Expand navigation",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

@Composable
private fun FloatingMiniPlayerPill(
    state: PlaybackUiState,
    progressFlow: StateFlow<PlaybackProgress>,
    compact: Boolean,
    ledgeAlphaProvider: () -> Float = { 1f },
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onDismissStop: () -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onOpenConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    val haptic = LocalHapticFeedback.current
    val cur = state.currentTrack
    val activeRemotePeer = if (!state.connectState.isLocalActiveSpeaker) {
        state.connectState.peers.firstOrNull {
            it.connected && it.deviceId == state.connectState.activeSpeakerId
        }
    } else {
        null
    }
    val hasConnectedPeer =
        state.connectState.peers.any { it.connected } ||
            state.connectState.pendingApprovals.isNotEmpty()
    val displayTitle = activeRemotePeer?.nowPlayingTitle?.ifBlank { null } ?: cur?.title ?: "Ready to play"
    val displaySubtitle = when {
        activeRemotePeer != null -> "On ${activeRemotePeer.deviceName} · ${activeRemotePeer.nowPlayingArtist}"
        cur != null -> cur.artist
        else -> "Tap a track to start"
    }
    val displayThumb = activeRemotePeer?.nowPlayingThumbnailUrl ?: cur?.thumbnailUrl
    val displayPlaying = activeRemotePeer?.isPlaying ?: state.isPlaying

    var visualDragX by remember { mutableFloatStateOf(0f) }
    var visualDragY by remember { mutableFloatStateOf(0f) }
    val animDragX by animateFloatAsState(
        targetValue = visualDragX,
        animationSpec = FerricDockSpring,
        label = "mini_drag_x",
    )
    val animDragY by animateFloatAsState(
        targetValue = visualDragY,
        animationSpec = FerricDockSpring,
        label = "mini_drag_y",
    )

    val pillShape = RoundedCornerShape(30.dp)
    val outerBackdrop = LocalBackdropState.current
    val seasonalLedges = LocalSeasonalLedges.current
    val latestLedgeAlpha by rememberUpdatedState(ledgeAlphaProvider)

    Box(
        modifier = modifier
            .height(60.dp)
            .reportSeasonalLedge(
                id = "mini_player",
                cornerRadius = 30.dp,
                xOffsetProvider = { animDragX * 0.42f },
                yOffsetProvider = { if (animDragY > 0f) animDragY * 0.65f else animDragY * 0.28f },
                alphaProvider = {
                    val dragAlpha = if (animDragY > 0f) (1f - (animDragY / 210f)).coerceIn(0.45f, 1f) else 1f
                    latestLedgeAlpha() * dragAlpha
                },
            )
            .offset {
                IntOffset(
                    x = (animDragX * 0.42f).roundToInt(),
                    y = (if (animDragY > 0f) animDragY * 0.65f else animDragY * 0.28f).roundToInt(),
                )
            }
            .graphicsLayer {
                alpha = if (animDragY > 0f) (1f - (animDragY / 210f)).coerceIn(0.45f, 1f) else 1f
            }
            .pointerInput(cur?.id, activeRemotePeer?.deviceId) {
                var dragX = 0f
                var dragY = 0f
                var scatterDistAccum = 0f
                detectDragGestures(
                    onDragStart = {
                        dragX = 0f
                        dragY = 0f
                        scatterDistAccum = 0f
                        visualDragX = 0f
                        visualDragY = 0f
                    },
                    onDragEnd = {
                        val absX = abs(dragX)
                        val absY = abs(dragY)
                        when {
                            dragY > 62f && absY > absX -> {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onDismissStop()
                            }
                            dragY < -50f && absY > absX -> onOpenFullPlayer()
                            dragX < -64f -> onNext()
                            dragX > 64f -> onPrev()
                        }
                        dragX = 0f
                        dragY = 0f
                        scatterDistAccum = 0f
                        visualDragX = 0f
                        visualDragY = 0f
                    },
                    onDragCancel = {
                        dragX = 0f
                        dragY = 0f
                        scatterDistAccum = 0f
                        visualDragX = 0f
                        visualDragY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                        visualDragX = dragX.coerceIn(-120f, 120f)
                        visualDragY = dragY.coerceIn(-90f, 130f)
                        scatterDistAccum += abs(dragAmount.x) + abs(dragAmount.y)
                        if (scatterDistAccum >= 46f) {
                            scatterDistAccum = 0f
                            val ledge = seasonalLedges?.ledges?.firstOrNull { it.id == "mini_player" && it.visible }
                            if (ledge != null) {
                                val touchRootX = ledge.effectiveLeftRootPx() + change.position.x
                                seasonalLedges.triggerScatter("mini_player", touchRootX, count = 4)
                            }
                        }
                    },
                )
            }
            .ferricPressableScale(0.985f)
            .shadow(
                elevation = 10.dp,
                shape = pillShape,
                ambientColor = Color.Black.copy(alpha = 0.24f),
                spotColor = Color.Black.copy(alpha = 0.32f),
            )
            .clip(pillShape)
            .clickable(onClick = onOpenFullPlayer),
    ) {
        // Optical Liquid Glass mini-player capsule (matched blur & smooth full-surface lens)
        CompositionLocalProvider(LocalBackdropState provides outerBackdrop) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .ferricLiquidGlass(
                        cornerRadius = 30.dp,
                        blurRadius = 2.4.dp,
                        refractionHeight = 20.dp,
                        refractionAmount = 20.dp,
                        chromaticDispersion = 0.78f,
                        saturation = 1.16f,
                        veilScale = 0.34f,
                        tier = GlassTier.HERO_LENS,
                        alwaysGlass = palette.isLiquidGlass,
                    ),
            )
        }
        CompositionLocalProvider(LocalBackdropState provides null) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkThumb(
                    url = displayThumb,
                    size = 44.dp,
                    cornerRadius = 22.dp,
                    isActive = displayPlaying,
                )
                Spacer(Modifier.width(10.dp))
                val miniShadow = if (palette.isLiquidGlass && !palette.isLight) {
                    Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 1f), blurRadius = 4f)
                } else {
                    null
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleMedium.copy(shadow = miniShadow),
                        fontWeight = FontWeight.SemiBold,
                        color = if (palette.isLiquidGlass && !palette.isLight) Color.White else palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = displaySubtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(shadow = miniShadow),
                        color = when {
                            activeRemotePeer != null -> palette.accent
                            palette.isLiquidGlass && !palette.isLight -> Color(0xFFDCE4F2)
                            else -> palette.textSecondary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!compact && (hasConnectedPeer || activeRemotePeer != null)) {
                    IconButton(
                        onClick = onOpenConnect,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Devices,
                            contentDescription = "Ferric Connect",
                            tint = palette.accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                } else if (!compact && cur != null) {
                    IconButton(
                        onClick = { onToggleLike(cur.id) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (cur.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = if (cur.liked) "Unlike" else "Like",
                            tint = if (cur.liked) palette.accent else palette.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = if (palette.isLight) palette.textPrimary else Color.White,
                    modifier = Modifier
                        .size(38.dp)
                        .ferricPressableScale(0.91f),
                ) {
                    IconButton(onClick = onTogglePlayPause) {
                        Icon(
                            imageVector = if (displayPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (displayPlaying) "Pause" else "Play",
                            tint = if (palette.isLight) Color.White else Color.Black,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onNext,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            MiniProgressBar(
                progressFlow = progressFlow,
                remotePositionMs = null,
                remoteDurationMs = activeRemotePeer?.durationMs?.toLong(),
                accent = palette.accent,
                trackColor = palette.textSecondary.copy(alpha = 0.16f),
            )
        }
        }
    }
}

@Composable
private fun MiniProgressBar(
    progressFlow: StateFlow<PlaybackProgress>,
    remotePositionMs: Long?,
    remoteDurationMs: Long?,
    accent: Color,
    trackColor: Color,
) {
    val progressState = progressFlow.collectAsStateWithLifecycle()
    val steppedFrac by remember(remotePositionMs, remoteDurationMs) {
        derivedStateOf {
            val progress = progressState.value
            val raw = if (remoteDurationMs != null && remoteDurationMs > 0L && remotePositionMs != null) {
                (remotePositionMs.toFloat() / remoteDurationMs.toFloat()).coerceIn(0f, 1f)
            } else if (progress.durationMs > 0L) {
                (progress.positionMs.toFloat() / progress.durationMs.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            (raw * 240f).roundToInt() / 240f
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .height(2.dp)
            .graphicsLayer {
                clip = true
                shape = RoundedCornerShape(1.dp)
            }
            .background(trackColor),
    ) {
        // Scale purely on RenderNode matrix, quantized to visible ~1dp steps (~1 Hz idle GPU cadence).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = steppedFrac
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .background(accent),
        )
    }
}

@Composable
fun AddToPlaylistDialog(
    track: FfiTrack,
    playlists: List<FfiPlaylist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (String) -> Unit,
    onCreateNewPlaylist: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    FerricAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Add \"${track.title}\"",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            if (playlists.isEmpty()) {
                Text(
                    text = "No playlists yet. Create one first.",
                    color = palette.textSecondary,
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(240.dp),
                ) {
                    itemsIndexed(playlists, key = { idx, pl -> "${idx}_${pl.id}" }) { _, pl ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .ferricGlassSurface(palette, cornerRadius = 12.dp, fallbackColor = palette.surface)
                                .clickable { onSelectPlaylist(pl.id) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    contentDescription = null,
                                    tint = palette.accent,
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        pl.name,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${sourceBadgeLabel(pl.source)} · ${pl.trackCount} songs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCreateNewPlaylist) {
                Text("New Playlist", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        },
    )
}

/**
 * Theme-synced floating notification pill replacing default opaque Material3 Snackbar cards.
 * Uses optical AGSL Liquid Glass when Liquid Glass mode is active, and matches solid/AMOLED/Warm
 * Cream surfaces, corner radius, font family, and dynamic accent across every theme.
 */
@Composable
fun FerricSnackbar(
    snackbarData: SnackbarData,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    val snackCorner = if (palette.isLiquidGlass) {
        24.dp
    } else {
        (palette.cornerRadiusDp.value * 1.15f).coerceIn(12f, 24f).dp
    }
    val shape = RoundedCornerShape(snackCorner)
    val glassTextShadow = if (palette.isLiquidGlass && !palette.isLight) {
        Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 1f), blurRadius = 4f)
    } else {
        null
    }
    val containerMod = modifier
        .widthIn(min = 160.dp, max = 420.dp)
        .shadow(
            elevation = if (palette.isLiquidGlass) 12.dp else 8.dp,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = 0.36f),
            spotColor = Color.Black.copy(alpha = 0.44f),
        )
        .let { base ->
            if (palette.isLiquidGlass) {
                base.ferricLiquidGlass(
                    cornerRadius = snackCorner,
                    blurRadius = 2.4.dp,
                    refractionHeight = 20.dp,
                    refractionAmount = 20.dp,
                    chromaticDispersion = 0.78f,
                    saturation = 1.16f,
                    veilScale = 0.36f,
                    alwaysGlass = true,
                    tier = GlassTier.HERO_LENS,
                )
            } else {
                base
                    .clip(shape)
                    .background(palette.elevated)
                    .border(
                        width = 1.dp,
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                palette.accent.copy(alpha = if (palette.isLight) 0.42f else 0.50f),
                                palette.border,
                                palette.border,
                            ),
                        ),
                        shape = shape,
                    )
            }
        }
        .clickable { snackbarData.dismiss() }

    Box(modifier = containerMod) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(palette.accent),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = snackbarData.visuals.message,
                style = MaterialTheme.typography.bodyMedium.copy(shadow = glassTextShadow),
                fontWeight = FontWeight.Medium,
                color = if (palette.isLiquidGlass && !palette.isLight) Color.White else palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            val actionLabel = snackbarData.visuals.actionLabel
            if (!actionLabel.isNullOrBlank()) {
                Spacer(Modifier.width(12.dp))
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge.copy(shadow = glassTextShadow),
                    fontWeight = FontWeight.Bold,
                    color = palette.accent,
                    modifier = Modifier.clickable { snackbarData.performAction() },
                )
            }
        }
    }
}

/**
 * In-window theme-synchronized startup update popup. Adapts surface, refraction, corner radius,
 * contrast, typography, and accent glow to whichever preset or custom theme is currently active.
 */
@Composable
fun FerricUpdateDialogOverlay(
    outcome: UpdateCheckOutcome,
    installState: ApkInstallStatus,
    onStartUpdate: (String) -> Unit,
    onInstallReady: (String, String) -> Unit,
    onCancelDownload: () -> Unit,
    onOpenReleaseFallback: (String) -> Unit,
    onLater: () -> Unit,
    onSkipVersion: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val backdrop = LocalBackdropState.current
    val releaseTag = outcome.tag?.takeIf { it.isNotBlank() } ?: "Latest"
    val targetUrl = outcome.releaseUrl?.takeIf { it.isNotBlank() }
        ?: "https://github.com/Raflyf/Ferric/releases"
    val isDownloading = installState is ApkInstallStatus.Downloading
    val activeTag = outcome.tag?.takeIf { it.isNotBlank() }
    val matchingDownload = (installState as? ApkInstallStatus.Downloading)
        ?.takeIf { activeTag == null || it.tag == activeTag }
    val matchingReady = (installState as? ApkInstallStatus.ReadyToInstall)
        ?.takeIf { activeTag == null || it.tag == activeTag }
    val matchingNeedsPerm = (installState as? ApkInstallStatus.NeedsInstallPermission)
        ?.takeIf { activeTag == null || it.tag == activeTag }
    val matchingInstalling = (installState as? ApkInstallStatus.Installing)
        ?.takeIf { activeTag == null || it.tag == activeTag }
    val matchingFailed = (installState as? ApkInstallStatus.Failed)
        ?.takeIf { activeTag == null || it.tag == activeTag }
    val readyApkPath = matchingReady?.apkPath ?: matchingNeedsPerm?.apkPath ?: matchingInstalling?.apkPath
    val cardCorner = if (palette.isLiquidGlass) {
        26.dp
    } else {
        palette.cornerRadiusDp.coerceIn(12.dp, 26.dp)
    }
    val shape = RoundedCornerShape(cardCorner)
    val buttonCorner = if (palette.isLiquidGlass) 999.dp else (cardCorner.value * 0.65f).coerceIn(8f, 18f).dp
    val buttonShape = RoundedCornerShape(buttonCorner)

    val titleColor = if (palette.isLiquidGlass && !palette.isLight) Color.White else palette.textPrimary
    val bodyColor = if (palette.isLiquidGlass && !palette.isLight) Color.White.copy(alpha = 0.84f) else palette.textSecondary
    val accentLum = palette.accent.luminance()
    val darkCtaInk = Color(0xFF0E0E13)
    val contrastWithDark = (accentLum + 0.05f) / (darkCtaInk.luminance() + 0.05f)
    val contrastWithWhite = (1.0f + 0.05f) / (accentLum + 0.05f)
    val onAccentColor = if (contrastWithDark >= contrastWithWhite) darkCtaInk else Color.White
    val outlineBorderColor = if (palette.isLiquidGlass && !palette.isLight) {
        Color.White.copy(alpha = 0.28f)
    } else {
        palette.border
    }
    val scrimColor = Color.Black.copy(
        alpha = when {
            palette.isLight -> 0.14f
            palette.isLiquidGlass -> 0.12f
            else -> 0.54f
        },
    )
    val glassTextShadow = if (palette.isLiquidGlass && !palette.isLight) {
        Shadow(color = Color.Black.copy(alpha = 0.48f), offset = Offset(0f, 1f), blurRadius = 4f)
    } else {
        null
    }

    var cardRestOffset by remember { mutableStateOf(Offset.Zero) }
    val scrimInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }

    BackHandler(onBack = onLater)

    dev.livelydesk.ferric.ui.theme.LegacyStaticBackdropBlurEffect(
        backdrop = backdrop,
        enabled = palette.isLiquidGlass,
        debounceMs = 60L,
        blurRadius = 9,
        saturation = 1.36f,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockUnderlyingTouches(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scrimColor)
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    onClick = onLater,
                ),
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 420.dp)
                .onGloballyPositioned { coords ->
                    cardRestOffset = coords.positionInRoot()
                }
                .clickable(
                    interactionSource = cardInteraction,
                    indication = null,
                    onClick = {},
                )
                .shadow(
                    elevation = if (palette.isLiquidGlass) 20.dp else 14.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.38f),
                    spotColor = palette.accent.copy(alpha = 0.24f),
                ),
        ) {
            if (palette.isLiquidGlass) {
                CompositionLocalProvider(LocalBackdropState provides backdrop) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .ferricLiquidGlass(
                                cornerRadius = cardCorner,
                                blurRadius = 2.6.dp,
                                refractionHeight = 22.dp,
                                refractionAmount = 20.dp,
                                chromaticDispersion = 0.78f,
                                saturation = 1.16f,
                                veilScale = 0.42f,
                                alwaysGlass = true,
                                tier = GlassTier.HERO_LENS,
                                accentGlow = palette.accent,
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
                        .border(
                            width = 1.dp,
                            brush = Brush.verticalGradient(
                                listOf(
                                    palette.accent.copy(alpha = if (palette.isLight) 0.42f else 0.50f),
                                    palette.border,
                                ),
                            ),
                            shape = shape,
                        ),
                )
            }

            CompositionLocalProvider(LocalBackdropState provides null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.accent.copy(alpha = if (palette.isLight) 0.14f else 0.20f))
                                .border(
                                    1.dp,
                                    palette.accent.copy(alpha = if (palette.isLight) 0.34f else 0.44f),
                                    RoundedCornerShape(14.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Update Available",
                                style = MaterialTheme.typography.titleLarge.copy(shadow = glassTextShadow),
                                color = titleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "v${BuildConfig.VERSION_NAME} -> $releaseTag",
                                style = MaterialTheme.typography.labelMedium.copy(shadow = glassTextShadow),
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = onLater,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close",
                                tint = bodyColor,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    val summaryText = outcome.summary?.takeIf { it.isNotBlank() }
                        ?: "A newer Ferric Android release ($releaseTag) is ready to install."
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodyMedium.copy(shadow = glassTextShadow),
                            color = bodyColor,
                        )
                    }

                    if (matchingDownload != null) {
                        Spacer(Modifier.height(14.dp))
                        val pct = matchingDownload.percent
                        val statusLabel = when {
                            pct == null -> "Connecting to release server..."
                            pct >= 100 -> "Verifying SHA-256 signature..."
                            else -> "Downloading update ($pct%)..."
                        }
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium.copy(shadow = glassTextShadow),
                            color = palette.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        if (pct == null || pct >= 100) {
                            LinearProgressIndicator(
                                color = palette.accent,
                                trackColor = outlineBorderColor.copy(alpha = 0.4f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = { pct / 100f },
                                color = palette.accent,
                                trackColor = outlineBorderColor.copy(alpha = 0.4f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                            )
                        }
                    } else if (readyApkPath != null) {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = if (matchingNeedsPerm != null) {
                                "Permission required: allow \"Install unknown apps\" to finish updating."
                            } else {
                                "Verified APK ready to install on this device."
                            },
                            style = MaterialTheme.typography.labelMedium.copy(shadow = glassTextShadow),
                            color = palette.accent,
                        )
                    } else if (matchingFailed != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = matchingFailed.message,
                            style = MaterialTheme.typography.bodySmall.copy(shadow = glassTextShadow),
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(Modifier.height(18.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (isDownloading) {
                                    onCancelDownload()
                                } else {
                                    onLater()
                                }
                            },
                            shape = buttonShape,
                            border = BorderStroke(1.dp, outlineBorderColor),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = if (isDownloading) "Cancel" else "Later",
                                style = MaterialTheme.typography.labelLarge,
                                color = titleColor,
                            )
                        }
                        if (matchingDownload == null) {
                            Button(
                                onClick = {
                                    when {
                                        readyApkPath != null -> onInstallReady(releaseTag, readyApkPath)
                                        !outcome.tag.isNullOrBlank() -> onStartUpdate(outcome.tag)
                                        else -> onOpenReleaseFallback(targetUrl)
                                    }
                                },
                                shape = buttonShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.accent,
                                    contentColor = onAccentColor,
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                                modifier = Modifier.weight(1.35f),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDownload,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = when {
                                        readyApkPath != null -> "Install Now"
                                        matchingFailed != null -> "Retry"
                                        else -> "Update"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    if (matchingFailed != null) {
                        TextButton(
                            onClick = { onOpenReleaseFallback(targetUrl) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .padding(top = 6.dp)
                                .heightIn(min = 32.dp),
                        ) {
                            Text(
                                text = "Download manually from GitHub",
                                style = MaterialTheme.typography.labelMedium,
                                color = bodyColor.copy(alpha = 0.85f),
                            )
                        }
                    } else if (!isDownloading && !outcome.tag.isNullOrBlank()) {
                        TextButton(
                            onClick = { onSkipVersion(outcome.tag) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .padding(top = 6.dp)
                                .heightIn(min = 32.dp),
                        ) {
                            Text(
                                text = "Skip $releaseTag",
                                style = MaterialTheme.typography.labelMedium,
                                color = bodyColor.copy(alpha = 0.82f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
private object NavMagnifierApi31Bridge {
    @androidx.annotation.DoNotInline
    fun createBlurEffect(blurPx: Float): androidx.compose.ui.graphics.RenderEffect =
        RenderEffect.createBlurEffect(
            blurPx,
            blurPx,
            Shader.TileMode.CLAMP,
        ).asComposeRenderEffect()
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object NavMagnifierApi33Bridge {
    @androidx.annotation.DoNotInline
    fun createShader(): Any? = runCatching { RuntimeShader(NAV_MAGNIFIER_AGSL) }.getOrNull()

    @androidx.annotation.DoNotInline
    fun createBlurEffect(blurPx: Float): androidx.compose.ui.graphics.RenderEffect =
        RenderEffect.createBlurEffect(
            blurPx,
            blurPx,
            Shader.TileMode.CLAMP,
        ).asComposeRenderEffect()

    @androidx.annotation.DoNotInline
    fun createLensEffect(
        shaderObj: Any?,
        bufW: Float,
        bufH: Float,
        halfW: Float,
        halfH: Float,
        offsetPx: Float,
        radiusPx: Float,
        zoomPower: Float,
        rimWidth: Float,
        chromaAberration: Float,
    ): androidx.compose.ui.graphics.RenderEffect? {
        val shader = shaderObj as? RuntimeShader ?: return null
        shader.setFloatUniform("bufferSize", bufW, bufH)
        shader.setFloatUniform("halfSize", halfW, halfH)
        shader.setFloatUniform("offset", offsetPx, offsetPx)
        shader.setFloatUniform("minHalf", radiusPx)
        shader.setFloatUniform("cornerRadius", radiusPx)
        shader.setFloatUniform("zoomPower", zoomPower)
        shader.setFloatUniform("rimWidth", rimWidth)
        shader.setFloatUniform("chromaAberration", chromaAberration)
        return RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}
