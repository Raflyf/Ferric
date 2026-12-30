package dev.livelydesk.ferric.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.security.MessageDigest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.livelydesk.ferric.core.SocialUiState
import dev.livelydesk.ferric.ui.components.FerricCustomPhotoBackdrop
import dev.livelydesk.ferric.ui.theme.FERRIC_MOTION_MS
import dev.livelydesk.ferric.ui.theme.FerricEaseOut
import dev.livelydesk.ferric.ui.theme.FerricPageEasing
import dev.livelydesk.ferric.ui.theme.FerricBackdropState
import dev.livelydesk.ferric.ui.theme.GlassTier
import dev.livelydesk.ferric.ui.theme.LegacyStaticBackdropBlurEffect
import dev.livelydesk.ferric.ui.theme.StaticLiquidGlassShaderEffect
import dev.livelydesk.ferric.ui.theme.LocalBackdropState
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.blockUnderlyingTouches
import dev.livelydesk.ferric.ui.theme.ferricBackdropSource
import dev.livelydesk.ferric.ui.theme.ferricDialogContainerColor
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.ui.theme.ferricPressableScale
import dev.livelydesk.ferric.ui.theme.rememberFerricBackdropState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import uniffi.ferric_mobile_ffi.FfiPlaylist
import uniffi.ferric_mobile_ffi.FfiSocialBlendBundle
import uniffi.ferric_mobile_ffi.FfiSocialDmThreadSummary
import uniffi.ferric_mobile_ffi.FfiSocialFeedItem
import uniffi.ferric_mobile_ffi.FfiSocialGroupSummary
import uniffi.ferric_mobile_ffi.FfiSocialJamRoom
import uniffi.ferric_mobile_ffi.FfiSocialMessageItem
import uniffi.ferric_mobile_ffi.FfiSocialProfileDetail
import uniffi.ferric_mobile_ffi.FfiSocialProfileSummary
import uniffi.ferric_mobile_ffi.FfiSocialSendMessageRequest
import uniffi.ferric_mobile_ffi.FfiSocialSharedTrack
import uniffi.ferric_mobile_ffi.FfiSocialUpdateProfileRequest
import uniffi.ferric_mobile_ffi.FfiSpotifyFollowUser
import uniffi.ferric_mobile_ffi.FfiSpotifyPublicProfile
import uniffi.ferric_mobile_ffi.FfiTrack

private enum class SocialTab(val label: String, val icon: ImageVector) {
    ACTIVITY("Activity", Icons.Rounded.GraphicEq),
    MESSAGES("Messages", Icons.AutoMirrored.Rounded.Chat),
    FRIENDS("Friends", Icons.Rounded.People),
    DISCOVER("Discover", Icons.Rounded.PersonSearch),
    JAM("Jam", Icons.Rounded.Groups),
    PROFILE("Profile", Icons.Rounded.AccountCircle),
}

private val SPOTIFY_GREEN = Color(0xFF1DB954)
private val BLEND_NEON_A = Color(0xFFFF3E7F)
private val BLEND_NEON_B = Color(0xFF7B61FF)
private val BLEND_NEON_C = Color(0xFF00E5A0)
private val PRIVATE_VIOLET = Color(0xFFA78BFA)
private val DANGER_RED = Color(0xFFEF4444)

private fun socialGreen(isLight: Boolean) = if (isLight) Color(0xFF0E7A38) else SPOTIFY_GREEN
private fun socialMint(isLight: Boolean) = if (isLight) Color(0xFF0B7A5C) else BLEND_NEON_C
private fun socialViolet(isLight: Boolean) = if (isLight) Color(0xFF5B3CC4) else PRIVATE_VIOLET
private fun socialIndigo(isLight: Boolean) = if (isLight) Color(0xFF4F38C7) else BLEND_NEON_B
private fun socialPink(isLight: Boolean) = if (isLight) Color(0xFFB81B54) else BLEND_NEON_A
private fun socialDanger(isLight: Boolean) = if (isLight) Color(0xFFB91C1C) else DANGER_RED

private fun adaptSocialSemanticColor(color: Color, isLight: Boolean): Color {
    if (!isLight) return color
    return when (color) {
        SPOTIFY_GREEN, Color(0xFF22C55E) -> Color(0xFF0E7A38)
        BLEND_NEON_C -> Color(0xFF0B7A5C)
        PRIVATE_VIOLET -> Color(0xFF5B3CC4)
        BLEND_NEON_B -> Color(0xFF4F38C7)
        BLEND_NEON_A -> Color(0xFFB81B54)
        DANGER_RED, Color(0xFFFF4D4F) -> Color(0xFFB91C1C)
        Color(0xFF94A3B8) -> Color(0xFF475569)
        else -> color
    }
}

private val REACTION_KEYS = listOf(
    "love" to "Love",
    "fire" to "Fire",
    "vibe" to "Vibe",
    "wow" to "Wow",
    "cry" to "Sad",
    "replay" to "Replay",
)

private fun reactionLabel(key: String): String =
    REACTION_KEYS.firstOrNull { it.first == key }?.second ?: "React"

private fun formatRelativeTime(unixSecs: Long): String {
    if (unixSecs <= 0L) return ""
    val diff = ((System.currentTimeMillis() / 1000L) - unixSecs).coerceAtLeast(0L)
    return when {
        diff < 60L -> "now"
        diff < 3600L -> "${diff / 60L}m"
        diff < 86400L -> "${diff / 3600L}h"
        else -> "${diff / 86400L}d"
    }
}

private fun emptySendRequest(
    recipientHandle: String = "",
    groupId: String? = null,
    body: String = "",
) = FfiSocialSendMessageRequest(
    recipientHandle = recipientHandle,
    groupId = groupId,
    body = body,
    trackId = null,
    trackTitle = null,
    trackArtist = null,
    trackThumbnailUrl = null,
    jamRoomCode = null,
    playlistId = null,
    playlistTitle = null,
    playlistCoverUrl = null,
    blendFriendHandle = null,
    blendScore = null,
)

/**
 * Full-screen Ferric Social Hub matching Spotify 2026 social capabilities across both
 * Ferric Social Native (Supabase — Spotify, YTM & Guest users) and Spotify-Native APIs:
 * - Friend Activity ("Listening Now") with 1-tap Play Along & direct Chat
 * - Full Messages v2: Inbox, 1-on-1 DMs, Group Chats, Message Requests (Accept/Decline/Block),
 *   Reactions, live auto-polling, Song Drops, Jam Invites, Shared Playlists & Blend Cards
 * - Mutual Friends / Followers / Following directory with inline quick actions (Chat, Blend, Jam, Follow Back/Unfollow)
 * - Unified Discover & Search (`@handle`, name, or `open.spotify.com/user/<id>`)
 * - Synchronized Ferric Jam Listening Rooms with Host Controls & collaborative shared queue
 * - Granular Privacy Controls including 6-hour auto-expiring Private Session
 */
@Composable
fun SocialSheet(
    social: SocialUiState,
    currentTrack: FfiTrack?,
    myPlaylists: List<FfiPlaylist>,
    trimMemoryTick: StateFlow<Int>? = null,
    customBgImagePath: String? = null,
    customBgDim: Float = 0.42f,
    customBgBlur: Float = 0.0f,
    customBgScale: Float = 1.0f,
    customBgOffsetX: Float = 0.0f,
    customBgOffsetY: Float = 0.0f,
    mySpotifyUserId: String = "",
    mySpotifyUserName: String = "",
    myYtmUserName: String = "",
    activeTabIdx: Int = 0,
    onSelectTab: (Int) -> Unit = {},
    onRefreshAll: () -> Unit,
    onUpdateProfile: (FfiSocialUpdateProfileRequest) -> Unit,
    onSearchProfiles: (String) -> Unit,
    onSearchSpotifyUsers: (String) -> Unit,
    onLookupSpotifyProfile: (String) -> Unit,
    onEnsureSocialPeopleLoaded: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onClearSelectedProfile: () -> Unit,
    onToggleFollow: (String, Boolean) -> Unit,
    onToggleSpotifyFollow: (String, Boolean) -> Unit,
    onLoadFollowList: (String?, Boolean, String, Boolean) -> Unit,
    onCloseFollowList: () -> Unit,
    onPublishPlaylist: (String) -> Unit,
    onPreviewLocalPlaylist: (String) -> Unit = {},
    onPreviewSharedPlaylist: (String) -> Unit = {},
    onSaveSharedPlaylist: (String) -> Unit,
    onPreviewSpotifyPlaylist: (String) -> Unit = {},
    onFollowAndImportSpotifyPlaylist: (String) -> Unit,
    onCreateBlend: (String) -> Unit,
    onClearBlend: () -> Unit,
    onSaveBlendPlaylist: (FfiSocialBlendBundle) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onSendMessage: (FfiSocialSendMessageRequest) -> Unit,
    onRefreshInboxAndThread: () -> Unit,
    onOpenDmThread: (String) -> Unit,
    onOpenGroupThread: (String) -> Unit,
    onCloseActiveThread: () -> Unit,
    onActOnThread: (String, String) -> Unit,
    onReactToMessage: (Long, Boolean, String) -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onRenameGroup: (String, String) -> Unit,
    onAddGroupMember: (String, String) -> Unit,
    onRemoveGroupMember: (String, String) -> Unit,
    onLeaveGroup: (String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onEditMessage: (Long, Boolean, String) -> Unit,
    onDeleteMessage: (Long, Boolean) -> Unit,
    onUnpublishPlaylist: (String) -> Unit,
    onRemoveFollower: (String) -> Unit,
    onRemoveFromJamQueue: (Int) -> Unit,
    onLoadFriendsList: (String?, String, Boolean) -> Unit,
    onLoadSpotifyFollowList: (Boolean, String?, String?) -> Unit,
    onRefreshLivePresenceSilent: (String, Boolean) -> Unit = { _, _ -> },
    onCreateJam: (String, Boolean) -> Unit,
    onJoinJam: (String) -> Unit,
    onRefreshJam: () -> Unit,
    onSyncJamPush: (Boolean?) -> Unit,
    onAddCurrentToJamQueue: () -> Unit,
    onLeaveJam: () -> Unit,
    onCopyJamCode: (String) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalFerricPalette.current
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
    val activeTab = SocialTab.entries[activeTabIdx.coerceIn(0, SocialTab.entries.lastIndex)]
    val unreadCount = social.inbox?.totalUnread?.toInt() ?: 0

    BackHandler {
        val isSpotifyList = social.followListKind == "sp_followers" || social.followListKind == "sp_following"
        when {
            activeTab == SocialTab.MESSAGES &&
                (!social.activePeerHandle.isNullOrBlank() || !social.activeGroupId.isNullOrBlank()) ->
                onCloseActiveThread()
            activeTab == SocialTab.DISCOVER && social.spotifyProfile != null ->
                onClearSelectedProfile()
            activeTab == SocialTab.DISCOVER && social.followListFromDiscover &&
                social.followListTitle != null && !isSpotifyList ->
                onCloseFollowList()
            activeTab == SocialTab.DISCOVER && social.activeBlend != null ->
                onClearBlend()
            activeTab == SocialTab.DISCOVER && social.selectedProfile != null ->
                onClearSelectedProfile()
            else -> onDismiss()
        }
    }

    // Live auto-refresh polling for Messages/Jam (10s) and Activity/Discover/Friends (20s), paused in background
    LaunchedEffect(isResumed, activeTab, social.activePeerHandle, social.activeGroupId, social.activeJam?.roomCode) {
        if (!isResumed) return@LaunchedEffect
        when (activeTab) {
            SocialTab.MESSAGES -> {
                val inThread = !social.activePeerHandle.isNullOrBlank() || !social.activeGroupId.isNullOrBlank()
                if (!inThread) {
                    onRefreshInboxAndThread()
                }
                while (true) {
                    delay(10_000L)
                    onRefreshInboxAndThread()
                }
            }
            SocialTab.ACTIVITY -> {
                onRefreshLivePresenceSilent("activity", true)
                while (true) {
                    delay(20_000L)
                    onRefreshLivePresenceSilent("activity", false)
                }
            }
            SocialTab.DISCOVER -> {
                onRefreshLivePresenceSilent("discover", true)
                while (true) {
                    delay(20_000L)
                    onRefreshLivePresenceSilent("discover", false)
                }
            }
            SocialTab.FRIENDS -> {
                onRefreshLivePresenceSilent("friends", true)
                while (true) {
                    delay(20_000L)
                    onRefreshLivePresenceSilent("friends", false)
                }
            }
            SocialTab.JAM -> {
                if (social.activeJam != null) {
                    while (true) {
                        delay(10_000L)
                        onRefreshJam()
                    }
                }
            }
            else -> Unit
        }
    }

    val socialBackdrop = rememberFerricBackdropState(preBlur = true)
    var needsSocialBackdropRehydrate by remember { mutableStateOf(false) }
    val latestSocialLg by rememberUpdatedState(palette.isLiquidGlass)
    LaunchedEffect(trimMemoryTick) {
        trimMemoryTick?.drop(1)?.collect {
            socialBackdrop.releaseCaches()
            needsSocialBackdropRehydrate = true
        }
    }
    DisposableEffect(lifecycleOwner, socialBackdrop) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START && needsSocialBackdropRehydrate) {
                needsSocialBackdropRehydrate = false
                if (latestSocialLg) {
                    socialBackdrop.requestRefresh()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val surfaceBg = palette.canvas
    val cardBg = if (palette.isLight) {
        palette.surface.copy(alpha = 0.96f)
    } else if (palette.isLiquidGlass) {
        palette.glassTint.copy(alpha = 0.42f)
    } else {
        palette.surface
    }
    val cardBorder = palette.border.copy(alpha = if (palette.isLight) 0.62f else 0.52f)
    val headerGlowBrush = remember(palette.accent, palette.isLight, surfaceBg) {
        Brush.verticalGradient(
            0.0f to palette.accent.copy(alpha = if (palette.isLight) 0.12f else 0.18f),
            0.22f to surfaceBg,
            1.0f to surfaceBg,
        )
    }

    LaunchedEffect(
        palette.accent,
        palette.isLight,
        palette.isLiquidGlass,
        surfaceBg,
        customBgImagePath,
        customBgDim,
        customBgBlur,
        customBgScale,
        customBgOffsetX,
        customBgOffsetY,
    ) {
        if (palette.isLiquidGlass) {
            socialBackdrop.requestRefresh()
        }
    }
    StaticLiquidGlassShaderEffect(
        backdrop = socialBackdrop,
        enabled = palette.isLiquidGlass,
        paused = !isResumed,
    )
    LegacyStaticBackdropBlurEffect(
        backdrop = socialBackdrop,
        enabled = palette.isLiquidGlass,
        paused = !isResumed,
        throttleMs = 120L,
        blurRadius = 9,
        saturation = 1.44f,
        maxDim = 144,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockUnderlyingTouches()
            .background(surfaceBg),
    ) {
        // Isolated skippable backdrop so Social polling/tab/chat recompositions never spuriously
        // re-record socialBackdrop or re-trigger StaticLiquidGlassShaderEffect toImageBitmap().
        val onSocialBgLoaded = remember(socialBackdrop) { { socialBackdrop.requestRefresh() } }
        SocialStaticBackdropLayer(
            socialBackdrop = socialBackdrop,
            isLiquidGlass = palette.isLiquidGlass,
            isLight = palette.isLight,
            accent = palette.accent,
            surfaceBg = surfaceBg,
            headerGlowBrush = headerGlowBrush,
            customBgImagePath = customBgImagePath,
            customBgDim = customBgDim,
            customBgBlur = customBgBlur,
            customBgScale = customBgScale,
            customBgOffsetX = customBgOffsetX,
            customBgOffsetY = customBgOffsetY,
            onLoaded = onSocialBgLoaded,
        )

        CompositionLocalProvider(
            LocalBackdropState provides if (palette.isLiquidGlass) socialBackdrop else null,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
            // Top editorial header synced to active theme palette
            val me = social.myProfile?.profile
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .ferricPressableScale(0.92f)
                        .clickable { onSelectTab(SocialTab.PROFILE.ordinal) },
                ) {
                    ProfileAvatarCircle(
                        displayName = me?.displayName?.ifBlank { me.handle } ?: "Ferric",
                        avatarUrl = me?.avatarUrl,
                        sizeDp = 42.dp,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Ferric Social",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                        if (me?.privateSessionActive == true) {
                            StatusBadge("Private 6h", socialViolet(palette.isLight))
                        } else if (me?.isPublic == true && me.shareActivity) {
                            StatusBadge("Live", socialGreen(palette.isLight))
                        } else if (me?.isPublic == true) {
                            StatusBadge("Online", socialGreen(palette.isLight))
                        }
                    }
                    Text(
                        text = when {
                            me != null -> "@${me.handle} · ${social.friends.size} friends · ${me.followersCount} followers"
                            !social.authError.isNullOrBlank() -> "Auth issue: ${social.authError.take(68)} · Tap refresh"
                            else -> "Connecting your social profile..."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (me == null && !social.authError.isNullOrBlank()) palette.accent else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                SocialHeaderRefreshButton(
                    isLoading = social.isLoading,
                    cardBg = cardBg,
                    onRefreshAll = onRefreshAll,
                )
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .ferricPressableScale(0.90f)
                        .ferricGlassSurface(
                            palette = palette,
                            cornerRadius = 999.dp,
                            tier = GlassTier.HERO_LENS,
                            fallbackColor = cardBg,
                        )
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Social",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            if (social.isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = palette.accent,
                    trackColor = Color.Transparent,
                )
            } else {
                HorizontalDivider(color = cardBorder)
            }

            // 6-tab pill bar (optical Liquid Glass capsules in Liquid Glass theme)
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(SocialTab.entries) { idx, tab ->
                    val selected = idx == activeTabIdx
                    val label = if (tab == SocialTab.MESSAGES && unreadCount > 0) {
                        "Messages ($unreadCount)"
                    } else {
                        tab.label
                    }
                    val pillBg by animateColorAsState(
                        targetValue = when {
                            selected -> palette.accent
                            palette.isLiquidGlass -> Color.Transparent
                            else -> cardBg
                        },
                        animationSpec = tween(durationMillis = 300, easing = FerricEaseOut),
                        label = "social_tab_bg",
                    )
                    val pillContent by animateColorAsState(
                        targetValue = if (selected) palette.onAccent else palette.textPrimary,
                        animationSpec = tween(durationMillis = 280, easing = FerricEaseOut),
                        label = "social_tab_fg",
                    )
                    Box(
                        modifier = Modifier
                            .ferricPressableScale(0.94f)
                            .ferricGlassSurface(
                                palette = palette,
                                cornerRadius = 999.dp,
                                tier = GlassTier.HERO_LENS,
                                accentGlow = if (selected) palette.accent else Color.Unspecified,
                                fallbackColor = pillBg,
                            )
                            .then(
                                if (palette.isLiquidGlass && selected) {
                                    Modifier.background(pillBg, RoundedCornerShape(999.dp))
                                } else {
                                    Modifier
                                },
                            )
                            .clickable { onSelectTab(idx) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = if (selected) palette.onAccent else palette.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = pillContent,
                            )
                        }
                    }
                }
            }

            // Tab content
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = {
                    val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                    val enter = slideInHorizontally(
                        animationSpec = tween(durationMillis = 400, easing = FerricPageEasing),
                    ) { dir * it / 5 } +
                        scaleIn(
                            initialScale = 0.97f,
                            animationSpec = tween(durationMillis = 400, easing = FerricPageEasing),
                        ) +
                        fadeIn(tween(durationMillis = 340, easing = FerricPageEasing))
                    val exit = slideOutHorizontally(
                        animationSpec = tween(durationMillis = 300, easing = FerricPageEasing),
                    ) { -dir * it / 6 } +
                        scaleOut(
                            targetScale = 0.975f,
                            animationSpec = tween(durationMillis = 300, easing = FerricPageEasing),
                        ) +
                        fadeOut(tween(durationMillis = 240, easing = FerricPageEasing))
                    enter togetherWith exit
                },
                modifier = Modifier.weight(1f),
                label = "social_tab_content",
            ) { tab ->
                when (tab) {
                    SocialTab.ACTIVITY -> ActivityFeedTab(
                        social = social,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onPlaySharedTracks = onPlaySharedTracks,
                        onOpenProfile = { handle ->
                            onSelectTab(SocialTab.DISCOVER.ordinal)
                            onOpenProfile(handle)
                        },
                        onStartChat = { handle ->
                            onSelectTab(SocialTab.MESSAGES.ordinal)
                            onOpenDmThread(handle)
                        },
                        onOpenMessages = {
                            onSelectTab(SocialTab.MESSAGES.ordinal)
                        },
                        onOpenDiscover = {
                            onSelectTab(SocialTab.DISCOVER.ordinal)
                        },
                        onOpenJam = {
                            onSelectTab(SocialTab.JAM.ordinal)
                        },
                    )

                    SocialTab.MESSAGES -> MessagesV2Tab(
                        social = social,
                        currentTrack = currentTrack,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onEnsureSocialPeopleLoaded = onEnsureSocialPeopleLoaded,
                        onOpenDmThread = onOpenDmThread,
                        onOpenGroupThread = onOpenGroupThread,
                        onCloseActiveThread = onCloseActiveThread,
                        onSendMessage = onSendMessage,
                        onEditMessage = onEditMessage,
                        onDeleteMessage = onDeleteMessage,
                        onActOnThread = onActOnThread,
                        onReactToMessage = onReactToMessage,
                        onCreateGroup = onCreateGroup,
                        onRenameGroup = onRenameGroup,
                        onAddGroupMember = onAddGroupMember,
                        onRemoveGroupMember = onRemoveGroupMember,
                        onLeaveGroup = onLeaveGroup,
                        onDeleteGroup = onDeleteGroup,
                        onPlaySharedTracks = onPlaySharedTracks,
                        onPreviewSharedPlaylist = onPreviewSharedPlaylist,
                        onSaveSharedPlaylist = onSaveSharedPlaylist,
                        onOpenBlend = { handle ->
                            onSelectTab(SocialTab.DISCOVER.ordinal)
                            onOpenProfile(handle)
                            onCreateBlend(handle)
                        },
                        onJoinJamCode = { code ->
                            onSelectTab(SocialTab.JAM.ordinal)
                            onJoinJam(code)
                        },
                        onToast = onToast,
                    )

                    SocialTab.FRIENDS -> FriendsDirectoryTab(
                        social = social,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onLoadFriends = { onLoadFriendsList(null, "Mutual Friends", false) },
                        onLoadFollowers = { onLoadFollowList(null, true, "My Followers", false) },
                        onLoadFollowing = { onLoadFollowList(null, false, "Following", false) },
                        onLoadSpotifyFollowers = { onLoadSpotifyFollowList(true, null, "Spotify Followers") },
                        onLoadSpotifyFollowing = { onLoadSpotifyFollowList(false, null, "Spotify Following") },
                        onLookupSpotifyProfile = { uid ->
                            onSelectTab(SocialTab.DISCOVER.ordinal)
                            onLookupSpotifyProfile(uid)
                        },
                        onOpenProfile = { handle ->
                            onSelectTab(SocialTab.DISCOVER.ordinal)
                            onOpenProfile(handle)
                        },
                        onChat = { handle ->
                            onSelectTab(SocialTab.MESSAGES.ordinal)
                            onOpenDmThread(handle)
                        },
                        onBlend = { handle ->
                            onSelectTab(SocialTab.DISCOVER.ordinal)
                            onOpenProfile(handle)
                            onCreateBlend(handle)
                        },
                        onInviteJam = { handle ->
                            val jam = social.activeJam
                            if (jam != null) {
                                onSendMessage(
                                    emptySendRequest(
                                        recipientHandle = handle,
                                        body = "Join my Jam: ${jam.roomName}",
                                    ).copy(jamRoomCode = jam.roomCode),
                                )
                                onSelectTab(SocialTab.MESSAGES.ordinal)
                                onOpenDmThread(handle)
                            } else {
                                onToast("Start or join a Jam room first")
                            }
                        },
                        onToggleFollow = onToggleFollow,
                        onRemoveFollower = onRemoveFollower,
                    )

                    SocialTab.DISCOVER -> DiscoverAndProfilesTab(
                        social = social,
                        mySpotifyUserId = mySpotifyUserId,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onSearchProfiles = onSearchProfiles,
                        onSearchSpotifyUsers = onSearchSpotifyUsers,
                        onLookupSpotifyProfile = onLookupSpotifyProfile,
                        onOpenProfile = onOpenProfile,
                        onClearSelectedProfile = onClearSelectedProfile,
                        onToggleFollow = onToggleFollow,
                        onToggleSpotifyFollow = onToggleSpotifyFollow,
                        onLoadFriendsList = { h, title -> onLoadFriendsList(h, title, true) },
                        onLoadFollowList = { h, followers, title -> onLoadFollowList(h, followers, title, true) },
                        onCloseFollowList = onCloseFollowList,
                        onPreviewSharedPlaylist = onPreviewSharedPlaylist,
                        onSaveSharedPlaylist = onSaveSharedPlaylist,
                        onPreviewSpotifyPlaylist = onPreviewSpotifyPlaylist,
                        onFollowAndImportSpotifyPlaylist = onFollowAndImportSpotifyPlaylist,
                        onCreateBlend = onCreateBlend,
                        onClearBlend = onClearBlend,
                        onSaveBlendPlaylist = onSaveBlendPlaylist,
                        onShareBlendInChat = { blend ->
                            onSendMessage(
                                emptySendRequest(
                                    recipientHandle = blend.friendHandle,
                                    body = "Our Ferric Blend is ${blend.tasteMatchPct}% (${blend.matchLevel})",
                                ).copy(
                                    blendFriendHandle = blend.friendHandle,
                                    blendScore = blend.tasteMatchPct,
                                ),
                            )
                            onSelectTab(SocialTab.MESSAGES.ordinal)
                            onOpenDmThread(blend.friendHandle)
                        },
                        onPlaySharedTracks = onPlaySharedTracks,
                        onMessageHandle = { handle ->
                            onSelectTab(SocialTab.MESSAGES.ordinal)
                            onOpenDmThread(handle)
                        },
                        onInviteJam = { handle ->
                            val jam = social.activeJam
                            if (jam != null) {
                                onSendMessage(
                                    emptySendRequest(
                                        recipientHandle = handle,
                                        body = "Join my Jam: ${jam.roomName}",
                                    ).copy(jamRoomCode = jam.roomCode),
                                )
                                onSelectTab(SocialTab.MESSAGES.ordinal)
                                onOpenDmThread(handle)
                            } else {
                                onToast("Start or join a Jam room first")
                            }
                        },
                    )

                    SocialTab.JAM -> JamRoomTab(
                        jam = social.activeJam,
                        friends = social.friends,
                        currentTrack = currentTrack,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onCreateJam = onCreateJam,
                        onJoinJam = onJoinJam,
                        onRefreshJam = onRefreshJam,
                        onSyncJamPush = onSyncJamPush,
                        onAddCurrentToJamQueue = onAddCurrentToJamQueue,
                        onRemoveFromJamQueue = onRemoveFromJamQueue,
                        onLeaveJam = onLeaveJam,
                        onCopyJamCode = onCopyJamCode,
                        onInviteFriend = { handle, jam ->
                            onSendMessage(
                                emptySendRequest(
                                    recipientHandle = handle,
                                    body = "Join my Jam: ${jam.roomName}",
                                ).copy(jamRoomCode = jam.roomCode),
                            )
                        },
                        onPlaySharedTracks = onPlaySharedTracks,
                    )

                    SocialTab.PROFILE -> MyProfileAndPrivacyTab(
                        social = social,
                        myPlaylists = myPlaylists,
                        mySpotifyUserId = mySpotifyUserId,
                        mySpotifyUserName = mySpotifyUserName,
                        myYtmUserName = myYtmUserName,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onUpdateProfile = onUpdateProfile,
                        onPublishPlaylist = onPublishPlaylist,
                        onPreviewLocalPlaylist = onPreviewLocalPlaylist,
                        onUnpublishPlaylist = onUnpublishPlaylist,
                        onOpenMessages = {
                            onSelectTab(SocialTab.MESSAGES.ordinal)
                        },
                        onOpenFriends = {
                            onSelectTab(SocialTab.FRIENDS.ordinal)
                            onLoadFriendsList(null, "Mutual Friends", false)
                        },
                        onOpenFollowList = { followers, title ->
                            onSelectTab(SocialTab.FRIENDS.ordinal)
                            onLoadFollowList(null, followers, title, false)
                        },
                    )
                }
            }
            }
        }
    }
}

@Composable
private fun ActivityFeedTab(
    social: SocialUiState,
    cardBg: Color,
    cardBorder: Color,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onOpenProfile: (String) -> Unit,
    onStartChat: (String) -> Unit,
    onOpenMessages: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenJam: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val unread = social.inbox?.totalUnread?.toInt() ?: 0
    val pendingReqs = social.inbox?.pendingRequestsCount?.toInt() ?: 0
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
    val hasLiveCard = isResumed && social.feed.any { it.source != "spotify" && it.isPlaying }
    val sharedLivePulseAlpha: () -> Float = if (hasLiveCard) {
        val pulseTransition = rememberInfiniteTransition(label = "live_pulse_shared")
        val pulseState = pulseTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "live_pulse_shared_alpha",
        )
        remember(pulseState) { { pulseState.value } }
    } else {
        { 1.0f }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "quick_hub_row") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SocialCard(
                    cardBg = cardBg,
                    cardBorder = if (unread > 0) palette.accent.copy(alpha = 0.55f) else cardBorder,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenMessages,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = null, tint = palette.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (unread > 0) "Chat ($unread)" else "Chat",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text("DMs & Groups", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                }
                SocialCard(
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenDiscover,
                ) {
                    Icon(Icons.Rounded.PersonSearch, contentDescription = null, tint = socialIndigo(palette.isLight), modifier = Modifier.size(20.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("Discover", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = palette.textPrimary)
                    Text("Ferric & Spotify", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                }
                SocialCard(
                    cardBg = cardBg,
                    cardBorder = if (social.activeJam != null) socialMint(palette.isLight).copy(alpha = 0.6f) else cardBorder,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenJam,
                ) {
                    Icon(Icons.Rounded.Groups, contentDescription = null, tint = socialMint(palette.isLight), modifier = Modifier.size(20.dp))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (social.activeJam != null) "Jam Live" else "Jam Room",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text("Listen together", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                }
            }
        }
        if (unread > 0 || pendingReqs > 0) {
            item(key = "inbox_banner") {
                SocialCard(cardBg, palette.accent.copy(alpha = 0.5f), onClick = onOpenMessages) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (pendingReqs > 0) {
                                    "$unread unread · $pendingReqs message request(s)"
                                } else {
                                    "$unread unread message(s)"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary,
                            )
                            Text(
                                text = "Tap to open Messages, groups, song drops & reactions",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                            )
                        }
                        StatusBadge("OPEN", palette.accent)
                    }
                }
            }
        }

        item(key = "feed_hdr") {
            Text(
                text = "FRIEND ACTIVITY · LISTENING NOW",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = palette.accent,
                letterSpacing = 0.8.sp,
            )
        }

        if (social.feed.isEmpty()) {
            item(key = "feed_empty") {
                SocialCard(cardBg, cardBorder) {
                    Text(
                        text = "No friend activity yet",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Follow friends in Discover to see what they are listening to live across Ferric and Spotify, then tap Play Along or jump straight into chat.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
        } else {
            itemsIndexed(
                items = social.feed,
                key = { idx, item -> "${idx}_${item.source}:${item.ownerAccount}:${item.trackId}:${item.updatedAt}" },
                contentType = { _, _ -> "activity_card" },
            ) { _, item ->
                FriendActivityCard(
                    item = item,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    livePulseAlphaProvider = sharedLivePulseAlpha,
                    onPlay = {
                        onPlaySharedTracks(
                            listOf(
                                FfiSocialSharedTrack(
                                    trackId = item.trackId,
                                    title = item.title,
                                    artist = item.artist,
                                    album = item.album,
                                    durationMs = 0uL,
                                    thumbnailUrl = item.thumbnailUrl,
                                    youtubeVideoId = null,
                                    spotifyId = null,
                                    pickedBy = null,
                                ),
                            ),
                            0,
                            "Friend Activity · @${item.handle}",
                            null,
                        )
                    },
                    onChat = {
                        if (item.source != "spotify" && item.handle.isNotBlank()) {
                            onStartChat(item.handle)
                        }
                    },
                    onOpenProfile = {
                        if (item.source != "spotify" && item.handle.isNotBlank()) {
                            onOpenProfile(item.handle)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun rememberSocialImageRequest(url: String?, sizeDp: androidx.compose.ui.unit.Dp): coil3.request.ImageRequest? {
    if (url.isNullOrBlank()) return null
    val context = androidx.compose.ui.platform.LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val targetPx = remember(sizeDp, density.density) {
        with(density) { sizeDp.roundToPx().coerceIn(48, 320) }
    }
    return remember(context, url, targetPx) {
        coil3.request.ImageRequest.Builder(context)
            .data(dev.livelydesk.ferric.util.ArtworkUrls.forTarget(url, targetPx))
            .size(targetPx, targetPx)
            .precision(coil3.size.Precision.INEXACT)
            .build()
    }
}

@Composable
private fun LivePulseBadge(alphaProvider: () -> Float) {
    Box(
        modifier = Modifier.graphicsLayer { alpha = alphaProvider() },
    ) {
        StatusBadge("LIVE", Color(0xFF22C55E))
    }
}

@Composable
private fun FriendActivityCard(
    item: FfiSocialFeedItem,
    cardBg: Color,
    cardBorder: Color,
    livePulseAlphaProvider: () -> Float,
    onPlay: () -> Unit,
    onChat: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val isSpotify = item.source == "spotify"
    val thumbReq = rememberSocialImageRequest(item.thumbnailUrl, 46.dp)
    SocialCard(cardBg, cardBorder) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.accent.copy(alpha = 0.18f))
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                if (thumbReq != null) {
                    AsyncImage(
                        model = thumbReq,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.accent)
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenProfile),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.displayName.ifBlank { "@${item.handle}" },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isSpotify) {
                        StatusBadge("Spotify", SPOTIFY_GREEN)
                    } else if (item.isPlaying) {
                        LivePulseBadge(livePulseAlphaProvider)
                    }
                }
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!isSpotify) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .ferricPressableScale(0.90f)
                        .ferricGlassSurface(
                            palette = palette,
                            cornerRadius = 999.dp,
                            tier = GlassTier.FROSTED_PANEL,
                            fallbackColor = palette.elevated,
                        )
                        .clickable(onClick = onChat),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Chat,
                        contentDescription = "Chat",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .ferricPressableScale(0.90f)
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 999.dp,
                        tier = GlassTier.FROSTED_PANEL,
                        accentGlow = palette.accent,
                        fallbackColor = palette.accent.copy(alpha = 0.16f),
                    )
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Play Along",
                    tint = palette.accent,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessagesV2Tab(
    social: SocialUiState,
    currentTrack: FfiTrack?,
    cardBg: Color,
    cardBorder: Color,
    onEnsureSocialPeopleLoaded: () -> Unit,
    onOpenDmThread: (String) -> Unit,
    onOpenGroupThread: (String) -> Unit,
    onCloseActiveThread: () -> Unit,
    onSendMessage: (FfiSocialSendMessageRequest) -> Unit,
    onEditMessage: (Long, Boolean, String) -> Unit,
    onDeleteMessage: (Long, Boolean) -> Unit,
    onActOnThread: (String, String) -> Unit,
    onReactToMessage: (Long, Boolean, String) -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onRenameGroup: (String, String) -> Unit,
    onAddGroupMember: (String, String) -> Unit,
    onRemoveGroupMember: (String, String) -> Unit,
    onLeaveGroup: (String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onPreviewSharedPlaylist: (String) -> Unit,
    onSaveSharedPlaylist: (String) -> Unit,
    onOpenBlend: (String) -> Unit,
    onJoinJamCode: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val inThread = !social.activePeerHandle.isNullOrBlank() || !social.activeGroupId.isNullOrBlank()

    // Inbox state persisted smoothly across transitions
    var inboxFilter by rememberSaveable { mutableIntStateOf(0) } // 0=Chats, 1=Groups, 2=Requests
    var showNewDm by rememberSaveable { mutableStateOf(false) }
    var newDmHandle by rememberSaveable { mutableStateOf("") }
    var showNewGroup by rememberSaveable { mutableStateOf(false) }
    var groupName by rememberSaveable { mutableStateOf("") }
    var groupHandles by rememberSaveable { mutableStateOf("") }

    AnimatedContent(
        targetState = inThread,
        transitionSpec = {
            if (targetState) {
                (slideInHorizontally(tween(400, easing = FerricPageEasing)) { it / 4 } +
                    scaleIn(initialScale = 0.97f, animationSpec = tween(400, easing = FerricPageEasing)) +
                    fadeIn(tween(340, easing = FerricPageEasing))) togetherWith
                    (slideOutHorizontally(tween(300, easing = FerricPageEasing)) { -it / 6 } +
                        fadeOut(tween(250, easing = FerricPageEasing)))
            } else {
                (slideInHorizontally(tween(380, easing = FerricPageEasing)) { -it / 4 } +
                    scaleIn(initialScale = 0.97f, animationSpec = tween(380, easing = FerricPageEasing)) +
                    fadeIn(tween(320, easing = FerricPageEasing))) togetherWith
                    (slideOutHorizontally(tween(300, easing = FerricPageEasing)) { it / 4 } +
                        fadeOut(tween(250, easing = FerricPageEasing)))
            }
        },
        modifier = Modifier.fillMaxSize(),
        label = "social_messages_stage",
    ) { showingThread ->
        if (showingThread) {
            ChatThreadView(
                social = social,
                currentTrack = currentTrack,
                cardBg = cardBg,
                cardBorder = cardBorder,
                onEnsureSocialPeopleLoaded = onEnsureSocialPeopleLoaded,
                onBack = onCloseActiveThread,
                onSendMessage = onSendMessage,
                onEditMessage = onEditMessage,
                onDeleteMessage = onDeleteMessage,
                onActOnThread = onActOnThread,
                onReactToMessage = onReactToMessage,
                onRenameGroup = onRenameGroup,
                onAddGroupMember = onAddGroupMember,
                onRemoveGroupMember = onRemoveGroupMember,
                onLeaveGroup = onLeaveGroup,
                onDeleteGroup = onDeleteGroup,
                onPlaySharedTracks = onPlaySharedTracks,
                onPreviewSharedPlaylist = onPreviewSharedPlaylist,
                onSaveSharedPlaylist = onSaveSharedPlaylist,
                onOpenBlend = onOpenBlend,
                onJoinJamCode = onJoinJamCode,
                onToast = onToast,
            )
            return@AnimatedContent
        }

        val allDms = social.inbox?.dmThreads.orEmpty()
        val dmThreads = remember(allDms) { allDms.filter { it.status != "pending" } }
        val requestThreads = remember(allDms) { allDms.filter { it.status == "pending" } }
        val groups = social.inbox?.groups.orEmpty()
        val quickDmCandidates = remember(social.friends, social.myFollowing, social.myFollowers) {
            (social.friends + social.myFollowing + social.myFollowers)
                .filter { !it.isSelf && it.handle.isNotBlank() }
                .distinctBy { it.handle.lowercase() }
        }
        val selectedNewGroupHandles = remember(groupHandles) {
            groupHandles.split(",", " ", ";")
                .map { it.trim().removePrefix("@").lowercase() }
                .filter { it.isNotBlank() }
                .toSet()
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "inbox_filter_row") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterPill("Chats (${dmThreads.size})", inboxFilter == 0, cardBg, cardBorder) { inboxFilter = 0 }
                    FilterPill("Groups (${groups.size})", inboxFilter == 1, cardBg, cardBorder) { inboxFilter = 1 }
                    val reqLabel = if (requestThreads.isNotEmpty()) "Requests (${requestThreads.size})" else "Requests"
                    FilterPill(reqLabel, inboxFilter == 2, cardBg, cardBorder) { inboxFilter = 2 }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            showNewDm = !showNewDm
                            if (showNewDm) {
                                showNewGroup = false
                                onEnsureSocialPeopleLoaded()
                            }
                        },
                        border = BorderStroke(1.dp, cardBorder),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("New DM", color = palette.textPrimary)
                    }
                    OutlinedButton(
                        onClick = {
                            showNewGroup = !showNewGroup
                            if (showNewGroup) {
                                showNewDm = false
                                onEnsureSocialPeopleLoaded()
                            }
                        },
                        border = BorderStroke(1.dp, socialIndigo(palette.isLight).copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.GroupAdd, contentDescription = null, tint = socialIndigo(palette.isLight), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("New Group", color = socialIndigo(palette.isLight))
                    }
                }
            }

            if (showNewDm) {
                item(key = "new_dm_card") {
                    SocialCard(cardBg, palette.accent.copy(alpha = 0.5f)) {
                        Text("Start a Direct Message", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.textPrimary)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = newDmHandle,
                                onValueChange = { newDmHandle = it },
                                label = { Text("Friend @handle") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                            )
                            Button(
                                onClick = {
                                    onOpenDmThread(newDmHandle)
                                    newDmHandle = ""
                                    showNewDm = false
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                            ) {
                                Text("Open")
                            }
                        }
                        if (quickDmCandidates.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                quickDmCandidates.take(12).forEach { f ->
                                    StatusBadge("@${f.handle}", palette.accent, onClick = {
                                        showNewDm = false
                                        onOpenDmThread(f.handle)
                                    })
                                }
                            }
                        }
                    }
                }
            }

            if (showNewGroup) {
                item(key = "new_group_card") {
                    SocialCard(cardBg, socialIndigo(palette.isLight).copy(alpha = 0.55f)) {
                        Text("Create Group Chat", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.textPrimary)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = groupName,
                            onValueChange = { groupName = it },
                            label = { Text("Group name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = groupHandles,
                            onValueChange = { groupHandles = it },
                            label = { Text("Selected @handles (or tap people below)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                        )
                        Spacer(Modifier.height(8.dp))
                        GroupMemberPickerPanel(
                            social = social,
                            excludedHandles = selectedNewGroupHandles,
                            cardBg = cardBg,
                            cardBorder = cardBorder,
                            actionLabel = "+ Add",
                            onSelectHandle = { handle ->
                                val cur = groupHandles.split(",", " ", ";")
                                    .map { it.trim().removePrefix("@").lowercase() }
                                    .filter { it.isNotBlank() }
                                    .toMutableSet()
                                cur.add(handle.lowercase())
                                groupHandles = cur.joinToString(", ")
                            },
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = {
                                val members = groupHandles.split(",", " ", ";")
                                    .map { it.trim().removePrefix("@").lowercase() }
                                    .filter { it.length >= 3 }
                                if (groupName.trim().length < 2) {
                                    onToast("Enter a group name (2+ characters)")
                                } else {
                                    onCreateGroup(groupName, members)
                                    groupName = ""
                                    groupHandles = ""
                                    showNewGroup = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F38C7), contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Create Group", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            when (inboxFilter) {
                1 -> {
                    if (groups.isEmpty()) {
                        item(key = "grp_empty") {
                            Text("No group chats yet. Tap \"New Group\" to drop songs together.", color = palette.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        itemsIndexed(groups, key = { idx, grp -> "${idx}_grp:${grp.groupId}" }) { _, grp ->
                            GroupThreadCard(grp, cardBg, cardBorder) { onOpenGroupThread(grp.groupId) }
                        }
                    }
                }
                2 -> {
                    if (requestThreads.isEmpty()) {
                        item(key = "req_empty") {
                            Text("No pending message requests. Messages from people you don't follow land here first.", color = palette.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        itemsIndexed(requestThreads, key = { idx, thr -> "${idx}_req:${thr.peerHandle}" }) { _, thr ->
                            DmThreadCard(thr, isRequest = true, cardBg, cardBorder) { onOpenDmThread(thr.peerHandle) }
                        }
                    }
                }
                else -> {
                    if (dmThreads.isEmpty()) {
                        item(key = "dm_empty") {
                            Text("No conversations yet. Start a DM or message a friend from the Friends tab.", color = palette.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        itemsIndexed(dmThreads, key = { idx, thr -> "${idx}_dm:${thr.peerHandle}" }) { _, thr ->
                            DmThreadCard(thr, isRequest = false, cardBg, cardBorder) { onOpenDmThread(thr.peerHandle) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupMemberPickerPanel(
    social: SocialUiState,
    excludedHandles: Set<String>,
    cardBg: Color,
    cardBorder: Color,
    actionLabel: String,
    onSelectHandle: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    var sourceFilter by rememberSaveable { mutableIntStateOf(0) } // 0=All, 1=Friends, 2=Following, 3=Followers
    var query by rememberSaveable { mutableStateOf("") }

    val friendsList = remember(social.friends, excludedHandles) {
        social.friends.filter { !it.isSelf && it.handle.isNotBlank() && it.handle.lowercase() !in excludedHandles }
    }
    val followingList = remember(social.myFollowing, excludedHandles) {
        social.myFollowing.filter { !it.isSelf && it.handle.isNotBlank() && it.handle.lowercase() !in excludedHandles }
    }
    val followersList = remember(social.myFollowers, excludedHandles) {
        social.myFollowers.filter { !it.isSelf && it.handle.isNotBlank() && it.handle.lowercase() !in excludedHandles }
    }
    val allCombined = remember(friendsList, followingList, followersList) {
        (friendsList + followingList + followersList).distinctBy { it.handle.lowercase() }
    }

    val activePool = when (sourceFilter) {
        1 -> friendsList
        2 -> followingList
        3 -> followersList
        else -> allCombined
    }
    val q = query.trim().lowercase()
    val filtered = remember(activePool, q) {
        if (q.isEmpty()) {
            activePool
        } else {
            activePool.filter {
                it.handle.lowercase().contains(q) || it.displayName.lowercase().contains(q)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(tween(durationMillis = 280, easing = FerricEaseOut)),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "SUGGESTED FROM FRIENDS, FOLLOWING & FOLLOWERS",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = palette.textSecondary,
            letterSpacing = 0.6.sp,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { FilterPill("All (${allCombined.size})", sourceFilter == 0, cardBg, cardBorder) { sourceFilter = 0 } }
            item { FilterPill("Friends (${friendsList.size})", sourceFilter == 1, cardBg, cardBorder) { sourceFilter = 1 } }
            item { FilterPill("Following (${followingList.size})", sourceFilter == 2, cardBg, cardBorder) { sourceFilter = 2 } }
            item { FilterPill("Followers (${followersList.size})", sourceFilter == 3, cardBg, cardBorder) { sourceFilter = 3 } }
        }
        if (allCombined.size > 4 || query.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Filter by name or @handle") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.fillMaxWidth(),
                colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
            )
        }
        if (filtered.isEmpty()) {
            Text(
                text = if (allCombined.isEmpty()) {
                    "No Friends, Following, or Followers loaded yet. Follow users in Discover or type any @handle directly."
                } else {
                    "No matching people left to add."
                },
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                filtered.take(12).forEach { prof ->
                    val relTag = when {
                        prof.isFriend -> "Friend"
                        prof.isFollowing -> "Following"
                        prof.followsYou -> "Follower"
                        else -> "Ferric"
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .ferricPressableScale(0.975f)
                            .ferricGlassSurface(
                                palette = palette,
                                cornerRadius = 14.dp,
                                tier = GlassTier.FROSTED_PANEL,
                                fallbackColor = palette.elevated.copy(alpha = if (palette.isLight) 0.85f else 0.65f),
                            )
                            .clickable { onSelectHandle(prof.handle) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ProfileAvatarCircle(prof.displayName.ifBlank { prof.handle }, prof.avatarUrl, 34.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = prof.displayName.ifBlank { "@${prof.handle}" },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "@${prof.handle} · $relTag",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            StatusBadge(actionLabel, BLEND_NEON_C)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DmThreadCard(
    thr: FfiSocialDmThreadSummary,
    isRequest: Boolean,
    cardBg: Color,
    cardBorder: Color,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val unread = thr.unreadCount.toInt()
    SocialCard(cardBg, if (unread > 0) palette.accent.copy(alpha = 0.55f) else cardBorder, onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ProfileAvatarCircle(thr.peerDisplayName, thr.peerAvatarUrl, 46.dp)
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = thr.peerDisplayName.ifBlank { "@${thr.peerHandle}" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isRequest) {
                        StatusBadge("REQ", BLEND_NEON_A)
                    } else if (thr.status == "blocked") {
                        StatusBadge("BLOCKED", DANGER_RED)
                    } else if (thr.isFriend) {
                        StatusBadge("FRIEND", BLEND_NEON_C)
                    }
                    if (thr.nowPlayingActive) {
                        StatusBadge("LIVE", Color(0xFF22C55E))
                    }
                }
                Text(
                    text = if (thr.lastSenderIsMine) "You: ${thr.lastMessagePreview}" else thr.lastMessagePreview,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (unread > 0) palette.textPrimary else palette.textSecondary,
                    fontWeight = if (unread > 0) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = formatRelativeTime(thr.lastMessageAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )
                if (unread > 0) {
                    Surface(shape = CircleShape, color = palette.accent) {
                        Text(
                            text = "$unread",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.onAccent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupThreadCard(
    grp: FfiSocialGroupSummary,
    cardBg: Color,
    cardBorder: Color,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val unread = grp.unreadCount.toInt()
    val groupAccent = socialIndigo(palette.isLight)
    SocialCard(cardBg, if (unread > 0) groupAccent.copy(alpha = 0.6f) else cardBorder, onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(groupAccent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Groups, contentDescription = null, tint = groupAccent)
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = grp.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val memberLabel = if (grp.memberCount == 1u) "1 member" else "${grp.memberCount} members"
                    StatusBadge(memberLabel, BLEND_NEON_B)
                }
                Text(
                    text = grp.lastMessagePreview,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (unread > 0) palette.textPrimary else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(formatRelativeTime(grp.lastMessageAt), style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                if (unread > 0) {
                    Surface(shape = CircleShape, color = Color(0xFF4F38C7)) {
                        Text(
                            text = "$unread",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatThreadView(
    social: SocialUiState,
    currentTrack: FfiTrack?,
    cardBg: Color,
    cardBorder: Color,
    onEnsureSocialPeopleLoaded: () -> Unit,
    onBack: () -> Unit,
    onSendMessage: (FfiSocialSendMessageRequest) -> Unit,
    onEditMessage: (Long, Boolean, String) -> Unit,
    onDeleteMessage: (Long, Boolean) -> Unit,
    onActOnThread: (String, String) -> Unit,
    onReactToMessage: (Long, Boolean, String) -> Unit,
    onRenameGroup: (String, String) -> Unit,
    onAddGroupMember: (String, String) -> Unit,
    onRemoveGroupMember: (String, String) -> Unit,
    onLeaveGroup: (String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onPreviewSharedPlaylist: (String) -> Unit,
    onSaveSharedPlaylist: (String) -> Unit,
    onOpenBlend: (String) -> Unit,
    onJoinJamCode: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val thread = social.activeThread
    val isGroup = !social.activeGroupId.isNullOrBlank()
    val peerHandle = social.activePeerHandle.orEmpty()
    val groupId = social.activeGroupId
    val messages = thread?.messages.orEmpty()

    var draftText by rememberSaveable(peerHandle, groupId) { mutableStateOf("") }
    var editingMsgId by remember(peerHandle, groupId) { mutableStateOf<Long?>(null) }
    var showGroupAdd by rememberSaveable(peerHandle, groupId) { mutableStateOf(false) }
    var newMemberHandle by rememberSaveable(peerHandle, groupId) { mutableStateOf("") }
    var renameGroupDraft by remember(groupId, thread?.title) { mutableStateOf(thread?.title.orEmpty()) }
    var showPlaylistPicker by rememberSaveable(peerHandle, groupId) { mutableStateOf(false) }
    var pickerMessageId by remember(peerHandle, groupId) { mutableStateOf<Long?>(null) }
    var confirmLeaveGroup by remember(groupId) { mutableStateOf(false) }
    var confirmDeleteGroup by remember(groupId) { mutableStateOf(false) }
    var lastSentSig by remember(peerHandle, groupId) { mutableStateOf("") }
    var lastSentAtMs by remember(peerHandle, groupId) { mutableLongStateOf(0L) }
    val isBlocked = !isGroup && thread?.status == "blocked"
    val mintColor = socialMint(palette.isLight)
    val indigoColor = socialIndigo(palette.isLight)
    val pinkColor = socialPink(palette.isLight)
    val dangerColor = socialDanger(palette.isLight)

    val sendWithDedup: (FfiSocialSendMessageRequest, String) -> Boolean = { req, sig ->
        val nowMs = System.currentTimeMillis()
        if (sig != lastSentSig || (nowMs - lastSentAtMs) > 1200L) {
            lastSentSig = sig
            lastSentAtMs = nowMs
            editingMsgId = null
            onSendMessage(req)
            true
        } else {
            false
        }
    }

    val listState = rememberLazyListState()
    var initialScrolled by remember(peerHandle, groupId) { mutableStateOf(false) }
    LaunchedEffect(peerHandle, groupId, messages.lastOrNull()?.id) {
        if (messages.isNotEmpty()) {
            val lastVis = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = listState.layoutInfo.totalItemsCount
            val nearBottom = total == 0 || lastVis >= (total - 3).coerceAtLeast(0)
            val newestMine = messages.lastOrNull()?.isMine == true
            if (!initialScrolled) {
                initialScrolled = true
                listState.scrollToItem(messages.lastIndex)
            } else if (nearBottom || newestMine) {
                listState.animateScrollToItem(messages.lastIndex)
            }
        }
    }

    if (confirmLeaveGroup && !groupId.isNullOrBlank()) {
        dev.livelydesk.ferric.ui.theme.FerricAlertDialog(
            onDismissRequest = { confirmLeaveGroup = false },
            title = { Text("Leave group?") },
            text = {
                Text(
                    "You will leave \"${thread?.title ?: "this group"}\" and stop receiving messages here.",
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmLeaveGroup = false
                        onLeaveGroup(groupId)
                    },
                ) {
                    Text("Leave", color = dangerColor, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLeaveGroup = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            },
        )
    }

    if (confirmDeleteGroup && !groupId.isNullOrBlank()) {
        dev.livelydesk.ferric.ui.theme.FerricAlertDialog(
            onDismissRequest = { confirmDeleteGroup = false },
            title = { Text("Delete group?") },
            text = {
                Text(
                    "This permanently deletes \"${thread?.title ?: "this group"}\" and its message history for everyone.",
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteGroup = false
                        showGroupAdd = false
                        onDeleteGroup(groupId)
                    },
                ) {
                    Text("Delete", color = dangerColor, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteGroup = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Thread Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = thread?.title ?: if (isGroup) "Group Chat" else "@$peerHandle",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = thread?.subtitle ?: "Loading...",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isGroup && !groupId.isNullOrBlank()) {
                IconButton(
                    onClick = {
                        showGroupAdd = !showGroupAdd
                        if (showGroupAdd) onEnsureSocialPeopleLoaded()
                    },
                ) {
                    Icon(Icons.Rounded.GroupAdd, contentDescription = "Add Member", tint = socialIndigo(palette.isLight))
                }
                OutlinedButton(
                    onClick = { confirmLeaveGroup = true },
                    border = BorderStroke(1.dp, dangerColor.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Leave", color = dangerColor, style = MaterialTheme.typography.labelSmall)
                }
            } else if (peerHandle.isNotBlank()) {
                val blocked = thread?.status == "blocked"
                IconButton(onClick = { onActOnThread(peerHandle, if (blocked) "unblock" else "block") }) {
                    Icon(
                        Icons.Rounded.Block,
                        contentDescription = if (blocked) "Unblock" else "Block",
                        tint = if (blocked) mintColor else palette.textSecondary,
                    )
                }
            }
        }
        HorizontalDivider(color = cardBorder)

        // Group Manager Panel: Rename, Current Members (Remove), Add Member Picker, Delete Group
        AnimatedVisibility(visible = isGroup && showGroupAdd && !groupId.isNullOrBlank()) {
            val activeGrp = remember(social.inbox?.groups, groupId) {
                social.inbox?.groups?.firstOrNull { it.groupId == groupId }
            }
            val myHandle = social.myProfile?.profile?.handle?.trim()?.lowercase().orEmpty()
            val memberList = activeGrp?.memberHandles.orEmpty()
            val existingHandles = remember(memberList) {
                memberList.map { it.trim().removePrefix("@").lowercase() }.toSet()
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 18.dp,
                        tier = GlassTier.FROSTED_PANEL,
                        fallbackColor = cardBg,
                    )
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = renameGroupDraft,
                        onValueChange = { renameGroupDraft = it },
                        label = { Text("Rename group") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                    )
                    Button(
                        onClick = {
                            if (groupId != null) {
                                onRenameGroup(groupId, renameGroupDraft)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    ) {
                        Text("Save")
                    }
                }
                if (memberList.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = "MEMBERS (${memberList.size}) · TAP × TO REMOVE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.textSecondary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            memberList.forEach { rawMem ->
                                val cleanMem = rawMem.trim().removePrefix("@")
                                val isSelfMem = cleanMem.equals(myHandle, ignoreCase = true)
                                StatusBadge(
                                    text = if (isSelfMem) "@$cleanMem (You)" else "@$cleanMem ×",
                                    color = if (isSelfMem) palette.accent else BLEND_NEON_B,
                                    onClick = if (!isSelfMem && groupId != null) {
                                        { onRemoveGroupMember(groupId, cleanMem) }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newMemberHandle,
                        onValueChange = { newMemberHandle = it },
                        label = { Text("Add member @handle") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                    )
                    Button(
                        onClick = {
                            if (groupId != null) {
                                onAddGroupMember(groupId, newMemberHandle)
                                newMemberHandle = ""
                                showGroupAdd = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F38C7), contentColor = Color.White),
                    ) {
                        Text("Add")
                    }
                }
                GroupMemberPickerPanel(
                    social = social,
                    excludedHandles = existingHandles,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    actionLabel = "+ Invite",
                    onSelectHandle = { picked ->
                        if (groupId != null) {
                            onAddGroupMember(groupId, picked)
                        }
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = {
                            if (groupId != null) {
                                confirmDeleteGroup = true
                            }
                        },
                        border = BorderStroke(1.dp, dangerColor.copy(alpha = 0.65f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = dangerColor, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Delete Group", color = dangerColor, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        // Message Request Banner (Accept / Decline / Block)
        if (!isGroup && thread?.status == "pending" && peerHandle.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 14.dp,
                        tier = GlassTier.FROSTED_PANEL,
                        accentGlow = palette.accent,
                        fallbackColor = palette.accent.copy(alpha = 0.14f),
                        borderColorOverride = palette.accent.copy(alpha = 0.45f),
                    ),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Message request from @$peerHandle",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "You don't follow this user yet. Accept to move this chat into your main inbox.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onActOnThread(peerHandle, "accept") },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accent,
                                contentColor = palette.onAccent,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Accept")
                        }
                        OutlinedButton(
                            onClick = { onActOnThread(peerHandle, "decline") },
                            border = BorderStroke(1.dp, cardBorder),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Decline", color = palette.textPrimary)
                        }
                        OutlinedButton(
                            onClick = { onActOnThread(peerHandle, "block") },
                            border = BorderStroke(1.dp, dangerColor.copy(alpha = 0.6f)),
                        ) {
                            Text("Block", color = dangerColor)
                        }
                    }
                }
            }
        }

        if (isBlocked && peerHandle.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 14.dp,
                        tier = GlassTier.FROSTED_PANEL,
                        fallbackColor = dangerColor.copy(alpha = 0.12f),
                        borderColorOverride = dangerColor.copy(alpha = 0.45f),
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "You blocked @$peerHandle. Unblock to send messages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusBadge("Unblock", mintColor) { onActOnThread(peerHandle, "unblock") }
                }
            }
        }

        // Bubbles List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (messages.isEmpty()) {
                item(key = "thr_empty") {
                    Text(
                        text = "Say hi, drop the song you're playing, share a playlist, or invite everyone to a Jam room.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                itemsIndexed(messages, key = { idx, msg -> "${idx}_${msg.isGroup}_${msg.id}" }) { _, msg ->
                    ChatBubbleRow(
                        msg = msg,
                        showSender = isGroup && !msg.isMine,
                        pickerOpen = pickerMessageId == msg.id,
                        onTogglePicker = {
                            pickerMessageId = if (pickerMessageId == msg.id) null else msg.id
                        },
                        onReact = { key ->
                            pickerMessageId = null
                            onReactToMessage(msg.id, msg.isGroup, key)
                        },
                        onStartEdit = {
                            pickerMessageId = null
                            editingMsgId = msg.id
                            draftText = msg.body
                        },
                        onDelete = {
                            pickerMessageId = null
                            if (editingMsgId == msg.id) {
                                editingMsgId = null
                                draftText = ""
                            }
                            onDeleteMessage(msg.id, msg.isGroup)
                        },
                        onPlayDrop = {
                            val tid = msg.trackId ?: return@ChatBubbleRow
                            onPlaySharedTracks(
                                listOf(
                                    FfiSocialSharedTrack(
                                        trackId = tid,
                                        title = msg.trackTitle.orEmpty(),
                                        artist = msg.trackArtist.orEmpty(),
                                        album = "",
                                        durationMs = 0uL,
                                        thumbnailUrl = msg.trackThumbnailUrl,
                                        youtubeVideoId = null,
                                        spotifyId = null,
                                        pickedBy = null,
                                    ),
                                ),
                                0,
                                "Song Drop · @${msg.senderHandle}",
                                null,
                            )
                        },
                        onPreviewPlaylist = { pid -> onPreviewSharedPlaylist(pid) },
                        onSavePlaylist = { pid -> onSaveSharedPlaylist(pid) },
                        onOpenBlend = { fh -> onOpenBlend(fh) },
                        onJoinJam = onJoinJamCode,
                    )
                }
            }
        }

        // Playlist Share Picker Strip
        AnimatedVisibility(visible = showPlaylistPicker && !isBlocked) {
            val pubPlaylists = social.myProfile?.publishedPlaylists.orEmpty()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 14.dp,
                        tier = GlassTier.FROSTED_PANEL,
                        fallbackColor = cardBg,
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Share a Published Playlist",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.accent,
                )
                if (pubPlaylists.isEmpty()) {
                    Text(
                        text = "Publish a playlist in Profile tab first, then share it here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(pubPlaylists, key = { idx, pl -> "${idx}_${pl.playlistId}" }) { _, pl ->
                            StatusBadge(pl.title, palette.accent, onClick = {
                                val bodyTxt = draftText.trim().ifEmpty { "Check out my playlist: ${pl.title}" }
                                val sent = sendWithDedup(
                                    emptySendRequest(
                                        recipientHandle = peerHandle,
                                        groupId = groupId,
                                        body = bodyTxt,
                                    ).copy(
                                        playlistId = pl.playlistId,
                                        playlistTitle = pl.title,
                                        playlistCoverUrl = pl.coverUrl,
                                    ),
                                    "pl:${pl.playlistId}:$bodyTxt",
                                )
                                if (sent) {
                                    draftText = ""
                                    showPlaylistPicker = false
                                }
                            })
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = cardBorder)

        // Rich Attachment Strip
        if (!isBlocked) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    ComposerChip("Drop Song", Icons.Rounded.MusicNote, palette.accent) {
                        if (currentTrack == null) {
                            onToast("Play a song first to drop it")
                        } else {
                            val bodyTxt = draftText.trim()
                            val sent = sendWithDedup(
                                emptySendRequest(recipientHandle = peerHandle, groupId = groupId, body = bodyTxt).copy(
                                    trackId = currentTrack.id,
                                    trackTitle = currentTrack.title,
                                    trackArtist = currentTrack.artist,
                                    trackThumbnailUrl = currentTrack.thumbnailUrl,
                                ),
                                "song:${currentTrack.id}:$bodyTxt",
                            )
                            if (sent) draftText = ""
                        }
                    }
                }
                item {
                    ComposerChip("Share Jam", Icons.Rounded.Groups, mintColor) {
                        val jam = social.activeJam
                        if (jam == null) {
                            onToast("Start or join a Jam room first")
                        } else {
                            val bodyTxt = draftText.trim().ifEmpty { "Join my Jam: ${jam.roomName}" }
                            val sent = sendWithDedup(
                                emptySendRequest(
                                    recipientHandle = peerHandle,
                                    groupId = groupId,
                                    body = bodyTxt,
                                ).copy(jamRoomCode = jam.roomCode),
                                "jam:${jam.roomCode}:$bodyTxt",
                            )
                            if (sent) draftText = ""
                        }
                    }
                }
                item {
                    ComposerChip("Playlist", Icons.AutoMirrored.Rounded.QueueMusic, indigoColor) {
                        showPlaylistPicker = !showPlaylistPicker
                    }
                }
                item {
                    ComposerChip("Blend", Icons.Rounded.AutoAwesome, pinkColor) {
                        val blend = social.activeBlend
                        if (blend == null) {
                            onToast("Open a friend's profile and create a Blend first")
                        } else {
                            val bodyTxt = draftText.trim().ifEmpty {
                                "Our Ferric Blend is ${blend.tasteMatchPct}% (${blend.matchLevel})"
                            }
                            val sent = sendWithDedup(
                                emptySendRequest(
                                    recipientHandle = peerHandle,
                                    groupId = groupId,
                                    body = bodyTxt,
                                ).copy(
                                    blendFriendHandle = blend.friendHandle,
                                    blendScore = blend.tasteMatchPct,
                                ),
                                "blend:${blend.friendHandle}:$bodyTxt",
                            )
                            if (sent) draftText = ""
                        }
                    }
                }
            }
        }

        // Editing Banner (when editing own message)
        AnimatedVisibility(visible = editingMsgId != null && !isBlocked) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 12.dp,
                        tier = GlassTier.FROSTED_PANEL,
                        accentGlow = palette.accent,
                        fallbackColor = palette.accent.copy(alpha = 0.14f),
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
                    Text(
                        text = "Editing message",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.accent,
                    )
                }
                StatusBadge("Cancel", palette.textSecondary) {
                    editingMsgId = null
                    draftText = ""
                }
            }
        }

        // Composer Text Input
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val submitDraft: () -> Unit = {
                if (!isBlocked) {
                    val trimmed = draftText.trim()
                    val editId = editingMsgId
                    if (trimmed.isNotEmpty()) {
                        if (editId != null) {
                            draftText = ""
                            editingMsgId = null
                            onEditMessage(editId, isGroup, trimmed)
                        } else {
                            sendWithDedup(
                                emptySendRequest(recipientHandle = peerHandle, groupId = groupId, body = trimmed),
                                "txt:$trimmed",
                            )
                            draftText = ""
                        }
                    }
                }
            }
            OutlinedTextField(
                value = draftText,
                onValueChange = { if (!isBlocked) draftText = it },
                enabled = !isBlocked,
                placeholder = {
                    Text(
                        when {
                            isBlocked -> "Unblock @$peerHandle to reply"
                            editingMsgId != null -> "Edit your message..."
                            isGroup -> "Message group..."
                            else -> "Message @$peerHandle..."
                        },
                    )
                },
                singleLine = false,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submitDraft() }),
                modifier = Modifier.weight(1f),
                colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
            )
            Surface(
                shape = CircleShape,
                color = if (isBlocked) palette.border else palette.accent,
                modifier = Modifier
                    .size(46.dp)
                    .then(if (!isBlocked) Modifier.ferricPressableScale(0.90f).clickable(onClick = submitDraft) else Modifier),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (editingMsgId != null) Icons.Rounded.Edit else Icons.AutoMirrored.Rounded.Send,
                        contentDescription = if (editingMsgId != null) "Save Edit" else "Send",
                        tint = if (isBlocked) palette.textSecondary else palette.onAccent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatBubbleRow(
    msg: FfiSocialMessageItem,
    showSender: Boolean,
    pickerOpen: Boolean,
    onTogglePicker: () -> Unit,
    onReact: (String) -> Unit,
    onStartEdit: () -> Unit,
    onDelete: () -> Unit,
    onPlayDrop: () -> Unit,
    onPreviewPlaylist: (String) -> Unit,
    onSavePlaylist: (String) -> Unit,
    onOpenBlend: (String) -> Unit,
    onJoinJam: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val align = if (msg.isMine) Alignment.End else Alignment.Start
    val bubbleColor = if (msg.isMine) palette.accent.copy(alpha = 0.22f) else palette.elevated.copy(alpha = 0.85f)
    val bubbleBorder = if (msg.isMine) palette.accent.copy(alpha = 0.45f) else palette.border.copy(alpha = 0.45f)
    val maxBubbleWidth = minOf(310f, LocalConfiguration.current.screenWidthDp * 0.78f).dp
    val mintColor = socialMint(palette.isLight)
    val indigoColor = socialIndigo(palette.isLight)
    val pinkColor = socialPink(palette.isLight)
    val dangerColor = socialDanger(palette.isLight)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = align,
    ) {
        if (showSender) {
            Text(
                text = "@${msg.senderHandle}",
                style = MaterialTheme.typography.labelSmall,
                color = mintColor,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        val bubbleShape = RoundedCornerShape(
            topStart = 16.dp,
            topEnd = 16.dp,
            bottomStart = if (msg.isMine) 16.dp else 4.dp,
            bottomEnd = if (msg.isMine) 4.dp else 16.dp,
        )
        Box(
            modifier = Modifier
                .widthIn(max = maxBubbleWidth)
                .ferricGlassSurface(
                    palette = palette,
                    cornerRadius = 16.dp,
                    tier = GlassTier.FROSTED_PANEL,
                    accentGlow = if (msg.isMine) palette.accent else Color.Unspecified,
                    fallbackColor = bubbleColor,
                    shapeOverride = bubbleShape,
                    borderColorOverride = bubbleBorder,
                )
                .then(
                    if (palette.isLiquidGlass && msg.isMine) {
                        Modifier.background(palette.accent.copy(alpha = 0.22f), bubbleShape)
                    } else {
                        Modifier
                    },
                )
                .clickable(onClick = onTogglePicker),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalAlignment = if (msg.isMine) Alignment.End else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (msg.body.isNotBlank()) {
                    Text(
                        text = msg.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                        textAlign = if (msg.isMine) TextAlign.End else TextAlign.Start,
                    )
                }

                // Song Drop Card
                val dropTitle = msg.trackTitle
                if (!msg.trackId.isNullOrBlank() && !dropTitle.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.accent.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onPlayDrop),
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = palette.accent)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dropTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(msg.trackArtist.orEmpty(), style = MaterialTheme.typography.labelSmall, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }

                // Shared Playlist Card (tap card to browse songs first, or tap + Save directly)
                val plId = msg.playlistId
                val plTitle = msg.playlistTitle
                if (!plId.isNullOrBlank() && !plTitle.isNullOrBlank()) {
                    Surface(
                        onClick = { onPreviewPlaylist(plId) },
                        shape = RoundedCornerShape(12.dp),
                        color = indigoColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, indigoColor.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .ferricPressableScale(0.97f),
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = indigoColor)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(plTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Tap to view songs", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                            }
                            StatusBadge("+ Save", indigoColor) { onSavePlaylist(plId) }
                        }
                    }
                }

                // Blend Card
                val blendHandle = msg.blendFriendHandle
                if (!blendHandle.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = pinkColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, pinkColor.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth().clickable { onOpenBlend(blendHandle) },
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = pinkColor)
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${msg.blendScore}% Ferric Blend", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = palette.textPrimary)
                                Text("with @$blendHandle · Tap to open", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                            }
                        }
                    }
                }

                // Jam Invite Card
                val jamCode = msg.jamRoomCode?.takeIf { it.length == 6 }
                if (jamCode != null) {
                    Button(
                        onClick = { onJoinJam(jamCode) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = mintColor,
                            contentColor = if (palette.isLight) Color.White else Color(0xFF0A1412),
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Join Jam · $jamCode", fontWeight = FontWeight.Bold)
                    }
                }

                Text(
                    text = formatRelativeTime(msg.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary.copy(alpha = 0.8f),
                )
            }
        }

        // Reaction Pills Row
        if (msg.reactions.isNotEmpty() || pickerOpen) {
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                msg.reactions.forEach { rx ->
                    val col = if (rx.reactedByMe) palette.accent else palette.textSecondary
                    StatusBadge("${reactionLabel(rx.key)} ${rx.count}", col, onClick = { onReact(rx.key) })
                }
            }
        }

        // Expandable 6-Reaction Picker + Own Message CRUD (Edit / Delete)
        AnimatedVisibility(visible = pickerOpen) {
            FlowRow(
                modifier = Modifier.padding(top = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                REACTION_KEYS.forEach { (key, label) ->
                    StatusBadge(label, mintColor, onClick = { onReact(key) })
                }
                if (msg.isMine) {
                    StatusBadge("Edit", palette.accent, onClick = onStartEdit)
                    StatusBadge("Delete", dangerColor, onClick = onDelete)
                }
            }
        }
    }
}

@Composable
private fun FriendsDirectoryTab(
    social: SocialUiState,
    cardBg: Color,
    cardBorder: Color,
    onLoadFriends: () -> Unit,
    onLoadFollowers: () -> Unit,
    onLoadFollowing: () -> Unit,
    onLoadSpotifyFollowers: () -> Unit,
    onLoadSpotifyFollowing: () -> Unit,
    onLookupSpotifyProfile: (String) -> Unit,
    onOpenProfile: (String) -> Unit,
    onChat: (String) -> Unit,
    onBlend: (String) -> Unit,
    onInviteJam: (String) -> Unit,
    onToggleFollow: (String, Boolean) -> Unit,
    onRemoveFollower: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val useFollowList = social.followListTitle != null && !social.followListFromDiscover
    val activeKind = if (useFollowList) (social.followListKind ?: "friends") else "friends"
    val isSpotifyMode = activeKind == "sp_followers" || activeKind == "sp_following"
    val displayed = if (useFollowList) social.followListProfiles else social.friends

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "friends_switcher") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterPill("Friends", activeKind == "friends", cardBg, cardBorder, onLoadFriends) }
                item { FilterPill("Followers", activeKind == "followers", cardBg, cardBorder, onLoadFollowers) }
                item { FilterPill("Following", activeKind == "following", cardBg, cardBorder, onLoadFollowing) }
                item { FilterPill("Spotify Flw", activeKind == "sp_followers", cardBg, cardBorder, onLoadSpotifyFollowers) }
                item { FilterPill("Spotify Flwg", activeKind == "sp_following", cardBg, cardBorder, onLoadSpotifyFollowing) }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = ((if (useFollowList) social.followListTitle else null)
                    ?: "Mutual Friends (${social.friends.size})").uppercase(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (isSpotifyMode) socialGreen(palette.isLight) else palette.textSecondary,
                letterSpacing = 0.7.sp,
            )
        }

        if (isSpotifyMode) {
            if (social.spotifyFollowList.isEmpty()) {
                item(key = "sp_friends_empty") {
                    SocialCard(cardBg, socialGreen(palette.isLight).copy(alpha = 0.35f)) {
                        Text(
                            text = social.spotifyFollowListNote
                                ?: "Tap Spotify Flw or Spotify Flwg to sync from your Spotify account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }
            } else {
                itemsIndexed(social.spotifyFollowList, key = { idx, sp -> "${idx}_sp_${sp.userId}" }) { _, sp ->
                    SpotifyFollowRowCard(
                        user = sp,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onOpenSpotify = { onLookupSpotifyProfile(sp.userId) },
                        onOpenFerric = { sp.matchedFerricHandle?.let(onOpenProfile) },
                        onChatFerric = { sp.matchedFerricHandle?.let(onChat) },
                        onBlendFerric = { sp.matchedFerricHandle?.let(onBlend) },
                    )
                }
            }
        } else if (displayed.isEmpty()) {
            item(key = "friends_empty") {
                SocialCard(cardBg, cardBorder) {
                    Text(
                        text = when (activeKind) {
                            "followers" -> "No followers yet."
                            "following" -> "You are not following anyone yet."
                            else -> "No mutual friends yet — follow someone back in Followers so they appear here with instant Chat, Blend & Jam buttons."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
        } else {
            itemsIndexed(displayed, key = { idx, prof -> "${idx}_${prof.ownerAccount}" }) { _, prof ->
                FriendActionRowCard(
                    prof = prof,
                    hasActiveJam = social.activeJam != null,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    onOpenProfile = { onOpenProfile(prof.handle) },
                    onChat = { onChat(prof.handle) },
                    onBlend = { onBlend(prof.handle) },
                    onInviteJam = { onInviteJam(prof.handle) },
                    onToggleFollow = { onToggleFollow(prof.handle, !prof.isFollowing) },
                    onRemoveFollower = if (useFollowList && activeKind == "followers" && !prof.isSelf) {
                        { onRemoveFollower(prof.handle) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun SpotifyFollowRowCard(
    user: FfiSpotifyFollowUser,
    cardBg: Color,
    cardBorder: Color,
    onOpenSpotify: () -> Unit,
    onOpenFerric: () -> Unit,
    onChatFerric: () -> Unit,
    onBlendFerric: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val ferricHandle = user.matchedFerricHandle
    SocialCard(
        cardBg = cardBg,
        cardBorder = if (ferricHandle != null) SPOTIFY_GREEN.copy(alpha = 0.55f) else cardBorder,
        onClick = { if (ferricHandle != null) onOpenFerric() else onOpenSpotify() },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ProfileAvatarCircle(user.displayName, user.avatarUrl, 44.dp)
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = user.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (ferricHandle != null) {
                        StatusBadge("ON FERRIC", BLEND_NEON_C)
                    } else {
                        StatusBadge("SPOTIFY", SPOTIFY_GREEN)
                    }
                }
                Text(
                    text = if (ferricHandle != null) {
                        "@$ferricHandle · Spotify ${user.userId}"
                    } else {
                        "@${user.userId} · ${user.followersCount} followers"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (ferricHandle != null) {
                OutlinedButton(
                    onClick = onChatFerric,
                    border = BorderStroke(1.dp, cardBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Chat", color = palette.textPrimary, style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = onBlendFerric,
                    border = BorderStroke(1.dp, socialIndigo(palette.isLight).copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Blend", color = socialIndigo(palette.isLight), style = MaterialTheme.typography.labelSmall)
                }
            }
            OutlinedButton(
                onClick = onOpenSpotify,
                border = BorderStroke(1.dp, socialGreen(palette.isLight).copy(alpha = 0.65f)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = if (ferricHandle == null) Modifier.weight(1f) else Modifier,
            ) {
                Text("Spotify Profile", color = socialGreen(palette.isLight), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun FriendActionRowCard(
    prof: FfiSocialProfileSummary,
    hasActiveJam: Boolean,
    cardBg: Color,
    cardBorder: Color,
    onOpenProfile: () -> Unit,
    onChat: () -> Unit,
    onBlend: () -> Unit,
    onInviteJam: () -> Unit,
    onToggleFollow: () -> Unit,
    onRemoveFollower: (() -> Unit)? = null,
) {
    val palette = LocalFerricPalette.current
    SocialCard(cardBg, cardBorder, onClick = onOpenProfile) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(modifier = Modifier.size(44.dp)) {
                ProfileAvatarCircle(prof.displayName, prof.avatarUrl, 44.dp)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(13.dp)
                        .clip(CircleShape)
                        .background(if (palette.isLight) Color.White else Color(0xFF0E1119))
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(if (prof.isOnline) Color(0xFF22C55E) else Color(0xFF71717A)),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = prof.displayName.ifBlank { prof.handle },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val providerTag = when (prof.authProvider.lowercase()) {
                        "spotify" -> "Spotify" to SPOTIFY_GREEN
                        "ytm" -> "YTM" to Color(0xFFFF4D4F)
                        "guest" -> "Guest" to Color(0xFF94A3B8)
                        else -> if (!prof.spotifyUserId.isNullOrBlank()) "Spotify" to SPOTIFY_GREEN else null
                    }
                    if (providerTag != null) {
                        StatusBadge(providerTag.first, providerTag.second)
                    }
                    if (prof.isFriend) {
                        StatusBadge("FRIEND", BLEND_NEON_C)
                    } else if (prof.followsYou && !prof.isFollowing) {
                        StatusBadge("Follows you", palette.accent)
                    }
                    StatusBadge(
                        text = if (prof.isOnline) "ONLINE" else "OFFLINE",
                        color = if (prof.isOnline) Color(0xFF22C55E) else if (palette.isLight) Color(0xFF475569) else Color(0xFFD4D4D8),
                    )
                }
                Text(
                    text = "@${prof.handle} · ${prof.followersCount} followers",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                val statusText = when {
                    prof.isOnline && prof.nowPlayingActive && !prof.nowPlayingTitle.isNullOrBlank() -> {
                        val artistPart = prof.nowPlayingArtist?.trim().orEmpty()
                        if (artistPart.isNotEmpty()) {
                            "Listening to ${prof.nowPlayingTitle} — $artistPart"
                        } else {
                            "Listening to ${prof.nowPlayingTitle}"
                        }
                    }
                    prof.isOnline -> "Not listening to anything"
                    else -> "Offline"
                }
                val statusColor = when {
                    prof.isOnline && prof.nowPlayingActive && !prof.nowPlayingTitle.isNullOrBlank() -> palette.accent
                    prof.isOnline -> socialMint(palette.isLight)
                    else -> palette.textSecondary.copy(alpha = 0.78f)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!prof.isSelf) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = onChat,
                    border = BorderStroke(1.dp, cardBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Chat", color = palette.textPrimary, style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = onBlend,
                    border = BorderStroke(1.dp, socialIndigo(palette.isLight).copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Blend", color = socialIndigo(palette.isLight), style = MaterialTheme.typography.labelSmall)
                }
                if (hasActiveJam) {
                    OutlinedButton(
                        onClick = onInviteJam,
                        border = BorderStroke(1.dp, socialMint(palette.isLight).copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Jam", color = socialMint(palette.isLight), style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (onRemoveFollower != null) {
                    OutlinedButton(
                        onClick = onRemoveFollower,
                        border = BorderStroke(1.dp, socialDanger(palette.isLight).copy(alpha = 0.55f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("Remove", color = socialDanger(palette.isLight), style = MaterialTheme.typography.labelSmall)
                    }
                }
                Button(
                    onClick = onToggleFollow,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (prof.isFollowing) palette.elevated else palette.accent,
                        contentColor = if (prof.isFollowing) palette.textPrimary else palette.onAccent,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (prof.isFollowing) "Following" else if (prof.followsYou) "Follow Back" else "Follow",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoverAndProfilesTab(
    social: SocialUiState,
    mySpotifyUserId: String,
    cardBg: Color,
    cardBorder: Color,
    onSearchProfiles: (String) -> Unit,
    onSearchSpotifyUsers: (String) -> Unit,
    onLookupSpotifyProfile: (String) -> Unit,
    onOpenProfile: (String) -> Unit,
    onClearSelectedProfile: () -> Unit,
    onToggleFollow: (String, Boolean) -> Unit,
    onToggleSpotifyFollow: (String, Boolean) -> Unit,
    onLoadFriendsList: (String?, String) -> Unit,
    onLoadFollowList: (String?, Boolean, String) -> Unit,
    onCloseFollowList: () -> Unit,
    onPreviewSharedPlaylist: (String) -> Unit,
    onSaveSharedPlaylist: (String) -> Unit,
    onPreviewSpotifyPlaylist: (String) -> Unit,
    onFollowAndImportSpotifyPlaylist: (String) -> Unit,
    onCreateBlend: (String) -> Unit,
    onClearBlend: () -> Unit,
    onSaveBlendPlaylist: (FfiSocialBlendBundle) -> Unit,
    onShareBlendInChat: (FfiSocialBlendBundle) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onMessageHandle: (String) -> Unit,
    onInviteJam: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var discoverFilter by rememberSaveable { mutableStateOf("all") }
    var discoverSort by rememberSaveable { mutableStateOf("live") }
    var showSortMenu by remember { mutableStateOf(false) }

    fun resolvedProvider(p: FfiSocialProfileSummary): String = when (p.authProvider.lowercase()) {
        "spotify" -> "spotify"
        "ytm" -> "ytm"
        "guest" -> "guest"
        else -> if (!p.spotifyUserId.isNullOrBlank()) "spotify" else "guest"
    }

    val filteredDiscover = remember(social.searchResults, discoverFilter, discoverSort) {
        val base = social.searchResults.filter { p ->
            when (discoverFilter) {
                "online" -> p.isOnline
                "listening" -> p.isOnline && p.nowPlayingActive && !p.nowPlayingTitle.isNullOrBlank()
                "offline" -> !p.isOnline
                "spotify" -> resolvedProvider(p) == "spotify"
                "ytm" -> resolvedProvider(p) == "ytm"
                "guest" -> resolvedProvider(p) == "guest"
                else -> true
            }
        }
        val platformOrder: (FfiSocialProfileSummary) -> Int = { p ->
            when (resolvedProvider(p)) {
                "spotify" -> 0
                "ytm" -> 1
                else -> 2
            }
        }
        val nameKey: (FfiSocialProfileSummary) -> String = { p ->
            p.displayName.ifBlank { p.handle }.lowercase()
        }
        when (discoverSort) {
            "offline" -> base.sortedWith(compareBy<FfiSocialProfileSummary> { it.isOnline }.thenBy(nameKey))
            "platform" -> base.sortedWith(
                compareBy<FfiSocialProfileSummary>(platformOrder)
                    .thenByDescending { it.isOnline }
                    .thenBy(nameKey),
            )
            "followers" -> base.sortedWith(
                compareByDescending<FfiSocialProfileSummary> { it.followersCount }
                    .thenByDescending { it.isOnline }
                    .thenBy(nameKey),
            )
            "name" -> base.sortedBy(nameKey)
            "friends" -> base.sortedWith(
                compareByDescending<FfiSocialProfileSummary> { it.isFriend }
                    .thenByDescending { it.followsYou }
                    .thenByDescending { it.isFollowing }
                    .thenByDescending { it.isOnline }
                    .thenBy(nameKey),
            )
            else -> base.sortedWith(
                compareByDescending<FfiSocialProfileSummary> { it.isOnline && it.nowPlayingActive }
                    .thenByDescending { it.isOnline }
                    .thenByDescending { it.presenceUpdatedAt }
                    .thenBy(nameKey),
            )
        }
    }

    val isSpotifyList = social.followListKind == "sp_followers" || social.followListKind == "sp_following"
    val discoverStage = when {
        social.spotifyProfile != null -> 3
        social.followListFromDiscover && social.followListTitle != null && !isSpotifyList -> 2
        social.selectedProfile != null -> 1
        else -> 0
    }

    AnimatedContent(
        targetState = discoverStage,
        transitionSpec = {
            val forward = targetState >= initialState
            val dir = if (forward) 1 else -1
            (slideInHorizontally(tween(400, easing = FerricPageEasing)) { dir * it / 4 } +
                scaleIn(initialScale = 0.97f, animationSpec = tween(400, easing = FerricPageEasing)) +
                fadeIn(tween(340, easing = FerricPageEasing))) togetherWith
                (slideOutHorizontally(tween(300, easing = FerricPageEasing)) { -dir * it / 6 } +
                    fadeOut(tween(250, easing = FerricPageEasing)))
        },
        modifier = Modifier.fillMaxSize(),
        label = "social_discover_stage",
    ) { stage ->
        when (stage) {
            3 -> {
                val spProf = social.spotifyProfile ?: return@AnimatedContent
                val isSelfSp = mySpotifyUserId.isNotBlank() &&
                    spProf.userId.equals(mySpotifyUserId, ignoreCase = true)
                SpotifyProfileDetailView(
                    profile = spProf,
                    isSelfAccount = isSelfSp,
                    myFerricHandle = social.myProfile?.profile?.handle.orEmpty(),
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    onBack = onClearSelectedProfile,
                    onToggleFollow = { onToggleSpotifyFollow(spProf.userId, !spProf.isFollowing) },
                    onChatFerric = onMessageHandle,
                    onOpenFerricProfile = { fh ->
                        onClearSelectedProfile()
                        onOpenProfile(fh)
                    },
                    onPreviewPlaylist = onPreviewSpotifyPlaylist,
                    onSavePlaylist = onFollowAndImportSpotifyPlaylist,
                )
            }
            2 -> {
                val listTitle = social.followListTitle ?: return@AnimatedContent
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "flw_back") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.clickable(onClick = onCloseFollowList),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                            Text(
                                text = listTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary,
                            )
                        }
                    }
                    if (social.followListProfiles.isEmpty()) {
                        item(key = "flw_empty") {
                            Text("No users in this list yet.", color = palette.textSecondary)
                        }
                    } else {
                        itemsIndexed(social.followListProfiles, key = { idx, prof -> "${idx}_${prof.ownerAccount}" }) { _, prof ->
                            FriendActionRowCard(
                                prof = prof,
                                hasActiveJam = social.activeJam != null,
                                cardBg = cardBg,
                                cardBorder = cardBorder,
                                onOpenProfile = { onOpenProfile(prof.handle) },
                                onChat = { onMessageHandle(prof.handle) },
                                onBlend = {
                                    onOpenProfile(prof.handle)
                                    onCreateBlend(prof.handle)
                                },
                                onInviteJam = { onInviteJam(prof.handle) },
                                onToggleFollow = { onToggleFollow(prof.handle, !prof.isFollowing) },
                            )
                        }
                    }
                }
            }
            1 -> {
                val selected = social.selectedProfile ?: return@AnimatedContent
                FerricProfileDetailView(
                    detail = selected,
                    blend = social.activeBlend,
                    hasActiveJam = social.activeJam != null,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    onBack = onClearSelectedProfile,
                    onToggleFollow = { onToggleFollow(selected.profile.handle, !selected.profile.isFollowing) },
                    onLoadFriends = { onLoadFriendsList(selected.profile.handle, "@${selected.profile.handle}'s Friends") },
                    onLoadFollowList = { followers, title ->
                        onLoadFollowList(selected.profile.handle, followers, title)
                    },
                    onCreateBlend = { onCreateBlend(selected.profile.handle) },
                    onClearBlend = onClearBlend,
                    onSaveBlendPlaylist = onSaveBlendPlaylist,
                    onShareBlendInChat = onShareBlendInChat,
                    onPreviewSharedPlaylist = onPreviewSharedPlaylist,
                    onSaveSharedPlaylist = onSaveSharedPlaylist,
                    onPlaySharedTracks = onPlaySharedTracks,
                    onMessage = { onMessageHandle(selected.profile.handle) },
                    onInviteJam = { onInviteJam(selected.profile.handle) },
                )
            }
            else -> {
                // Main Discover Search + Directory (Ferric + Direct Spotify User Search)
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "discover_search") {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = { Text("Search @handle, name, or Spotify user/link") },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textSecondary) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onSearchProfiles(searchQuery) }),
                            modifier = Modifier.fillMaxWidth(),
                            colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onSearchProfiles(searchQuery) },
                                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Search Ferric")
                            }
                            OutlinedButton(
                                onClick = { onSearchSpotifyUsers(searchQuery) },
                                border = BorderStroke(1.dp, socialGreen(palette.isLight).copy(alpha = 0.65f)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Search Spotify", color = socialGreen(palette.isLight))
                            }
                        }
                    }

                    item(key = "discover_lbl") {
                        val sortChipLabel = when (discoverSort) {
                            "offline" -> "Sort: Offline"
                            "platform" -> "Sort: Platform"
                            "followers" -> "Sort: Followers"
                            "name" -> "Sort: A-Z"
                            "friends" -> "Sort: Friends"
                            else -> "Sort: Live"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val hdrSuffix = if (!social.spotifySearchActive && discoverFilter != "all") {
                                " · ${filteredDiscover.size}/${social.searchResults.size}"
                            } else {
                                ""
                            }
                            Text(
                                text = "${social.searchLabel.uppercase()}$hdrSuffix",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textSecondary,
                                letterSpacing = 0.7.sp,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (social.spotifySearchActive) {
                                StatusBadge("Back to Ferric", palette.accent) {
                                    searchQuery = ""
                                    onSearchProfiles("")
                                }
                            } else {
                                Box {
                                    StatusBadge("$sortChipLabel ▾", palette.accent) {
                                        showSortMenu = true
                                    }
                                    DropdownMenu(
                                        expanded = showSortMenu,
                                        onDismissRequest = { showSortMenu = false },
                                        containerColor = palette.surface,
                                    ) {
                                        listOf(
                                            "live" to "Online & Live",
                                            "offline" to "Offline First",
                                            "platform" to "Platform (Spotify · YTM · Guest)",
                                            "followers" to "Most Followers",
                                            "name" to "Name A–Z",
                                            "friends" to "Friends First",
                                        ).forEach { (key, label) ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (discoverSort == key) "✓ $label" else label,
                                                        fontWeight = if (discoverSort == key) FontWeight.Bold else FontWeight.Normal,
                                                        color = if (discoverSort == key) palette.accent else palette.textPrimary,
                                                    )
                                                },
                                                onClick = {
                                                    discoverSort = key
                                                    showSortMenu = false
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!social.spotifySearchActive && social.searchResults.isNotEmpty()) {
                        item(key = "discover_filters") {
                            val allCnt = social.searchResults.size
                            val onlineCnt = social.searchResults.count { it.isOnline }
                            val listenCnt = social.searchResults.count { it.isOnline && it.nowPlayingActive && !it.nowPlayingTitle.isNullOrBlank() }
                            val offlineCnt = social.searchResults.count { !it.isOnline }
                            val spCnt = social.searchResults.count { resolvedProvider(it) == "spotify" }
                            val ytmCnt = social.searchResults.count { resolvedProvider(it) == "ytm" }
                            val guestCnt = social.searchResults.count { resolvedProvider(it) == "guest" }
                            val filterSpecs = listOf(
                                Triple("all", "All ($allCnt)", palette.accent),
                                Triple("online", "Online ($onlineCnt)", Color(0xFF22C55E)),
                                Triple("listening", "Listening ($listenCnt)", BLEND_NEON_C),
                                Triple("offline", "Offline ($offlineCnt)", if (palette.isLight) Color(0xFF475569) else Color(0xFFD4D4D8)),
                                Triple("spotify", "Spotify ($spCnt)", SPOTIFY_GREEN),
                                Triple("ytm", "YTM ($ytmCnt)", Color(0xFFFF4D4F)),
                                Triple("guest", "Guest ($guestCnt)", Color(0xFF94A3B8)),
                            )
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                items(filterSpecs, key = { it.first }) { (key, label, tint) ->
                                    val selected = discoverFilter == key
                                    val safeTint = adaptSocialSemanticColor(tint, palette.isLight)
                                    Box(
                                        modifier = Modifier
                                            .ferricPressableScale(0.95f)
                                            .clip(CircleShape)
                                            .background(
                                                if (selected) {
                                                    safeTint.copy(alpha = if (palette.isLight) 0.20f else 0.26f)
                                                } else if (palette.isLight) {
                                                    Color(0xCCF4F6FA)
                                                } else {
                                                    Color(0x990E111A)
                                                },
                                            )
                                            .border(
                                                width = if (selected) 1.2.dp else 0.9.dp,
                                                color = if (selected) safeTint.copy(alpha = 0.78f) else cardBorder,
                                                shape = CircleShape,
                                            )
                                            .clickable { discoverFilter = key }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) safeTint else palette.textSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (social.spotifySearchActive) {
                        if (!social.spotifySearchNote.isNullOrBlank()) {
                            item(key = "discover_sp_note") {
                                Text(
                                    text = social.spotifySearchNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                        if (social.spotifySearchResults.isEmpty()) {
                            item(key = "discover_sp_empty") {
                                Text(
                                    text = "No matching Spotify users found. Try another display name, username, or paste an open.spotify.com/user/<id> link.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                )
                            }
                        } else {
                            itemsIndexed(social.spotifySearchResults, key = { idx, u -> "${idx}_spsearch_${u.userId}" }) { _, user ->
                                SpotifyFollowRowCard(
                                    user = user,
                                    cardBg = cardBg,
                                    cardBorder = cardBorder,
                                    onOpenSpotify = { onLookupSpotifyProfile(user.userId) },
                                    onOpenFerric = { user.matchedFerricHandle?.let(onOpenProfile) },
                                    onChatFerric = { user.matchedFerricHandle?.let(onMessageHandle) },
                                    onBlendFerric = {
                                        user.matchedFerricHandle?.let { h ->
                                            onOpenProfile(h)
                                            onCreateBlend(h)
                                        }
                                    },
                                )
                            }
                        }
                    } else if (social.searchResults.isEmpty()) {
                        item(key = "discover_empty") {
                            Text(
                                text = "No matching public profiles yet. Try searching a @handle, or tap \"Search Spotify\" to find any Spotify user directly.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                            )
                        }
                    } else if (filteredDiscover.isEmpty()) {
                        item(key = "discover_filter_empty") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "No users match this filter.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                )
                                StatusBadge("Show All", palette.accent) {
                                    discoverFilter = "all"
                                }
                            }
                        }
                    } else {
                        itemsIndexed(filteredDiscover, key = { idx, prof -> "${idx}_${prof.ownerAccount}" }) { _, prof ->
                            FriendActionRowCard(
                                prof = prof,
                                hasActiveJam = social.activeJam != null,
                                cardBg = cardBg,
                                cardBorder = cardBorder,
                                onOpenProfile = { onOpenProfile(prof.handle) },
                                onChat = { onMessageHandle(prof.handle) },
                                onBlend = {
                                    onOpenProfile(prof.handle)
                                    onCreateBlend(prof.handle)
                                },
                                onInviteJam = { onInviteJam(prof.handle) },
                                onToggleFollow = { onToggleFollow(prof.handle, !prof.isFollowing) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FerricProfileDetailView(
    detail: FfiSocialProfileDetail,
    blend: FfiSocialBlendBundle?,
    hasActiveJam: Boolean,
    cardBg: Color,
    cardBorder: Color,
    onBack: () -> Unit,
    onToggleFollow: () -> Unit,
    onLoadFriends: () -> Unit,
    onLoadFollowList: (Boolean, String) -> Unit,
    onCreateBlend: () -> Unit,
    onClearBlend: () -> Unit,
    onSaveBlendPlaylist: (FfiSocialBlendBundle) -> Unit,
    onShareBlendInChat: (FfiSocialBlendBundle) -> Unit,
    onPreviewSharedPlaylist: (String) -> Unit,
    onSaveSharedPlaylist: (String) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onMessage: () -> Unit,
    onInviteJam: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val p = detail.profile
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "prof_back") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.clickable(onClick = onBack),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                Text("Back to Discover", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
            }
        }

        item(key = "prof_hero") {
            SocialCard(cardBg, cardBorder) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(modifier = Modifier.size(60.dp)) {
                        ProfileAvatarCircle(p.displayName, p.avatarUrl, 60.dp)
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(if (palette.isLight) Color.White else Color(0xFF0E1119))
                                .padding(2.5.dp)
                                .clip(CircleShape)
                                .background(if (p.isOnline) Color(0xFF22C55E) else Color(0xFF71717A)),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = p.displayName.ifBlank { p.handle },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            val providerTag = when (p.authProvider.lowercase()) {
                                "spotify" -> "Spotify" to SPOTIFY_GREEN
                                "ytm" -> "YTM" to Color(0xFFFF4D4F)
                                "guest" -> "Guest" to Color(0xFF94A3B8)
                                else -> if (!p.spotifyUserId.isNullOrBlank()) "Spotify" to SPOTIFY_GREEN else null
                            }
                            if (providerTag != null) {
                                StatusBadge(providerTag.first, providerTag.second)
                            }
                            if (p.isFriend) {
                                StatusBadge("FRIEND", BLEND_NEON_C)
                            }
                        }
                        Text(
                            text = "@${p.handle} · ${if (p.isOnline) "Online" else "Offline"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        val detailListening = when {
                            p.isOnline && p.nowPlayingActive && !p.nowPlayingTitle.isNullOrBlank() -> {
                                val art = p.nowPlayingArtist?.trim().orEmpty()
                                if (art.isNotEmpty()) "Listening to ${p.nowPlayingTitle} — $art" else "Listening to ${p.nowPlayingTitle}"
                            }
                            p.isOnline -> "Not listening to anything"
                            else -> null
                        }
                        if (detailListening != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = detailListening,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (p.nowPlayingActive) palette.accent else socialMint(palette.isLight),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = "Friends",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = socialMint(palette.isLight),
                                modifier = Modifier.clickable { onLoadFriends() },
                            )
                            Text(
                                text = "${p.followersCount} Followers",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.accent,
                                modifier = Modifier.clickable {
                                    onLoadFollowList(true, "@${p.handle}'s Followers")
                                },
                            )
                            Text(
                                text = "${p.followingCount} Following",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.accent,
                                modifier = Modifier.clickable {
                                    onLoadFollowList(false, "@${p.handle} Following")
                                },
                            )
                        }
                    }
                }
                if (p.bio.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(p.bio, style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
                }
                if (detail.topArtists.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Top Artists: ${detail.topArtists.joinToString(" · ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
                if (!p.isSelf) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onToggleFollow,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (p.isFollowing) palette.elevated else palette.accent,
                                contentColor = if (p.isFollowing) palette.textPrimary else palette.onAccent,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (p.isFollowing) "Following" else if (p.followsYou) "Follow Back" else "Follow")
                        }
                        Button(
                            onClick = onCreateBlend,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F38C7), contentColor = Color.White),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Blend")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onMessage,
                            border = BorderStroke(1.dp, cardBorder),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Message", color = palette.textPrimary)
                        }
                        if (hasActiveJam) {
                            OutlinedButton(
                                onClick = onInviteJam,
                                border = BorderStroke(1.dp, socialMint(palette.isLight).copy(alpha = 0.6f)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Invite Jam", color = socialMint(palette.isLight))
                            }
                        }
                    }
                }
            }
        }

        if (blend != null) {
            item(key = "blend_story_card") {
                BlendStoryCard(
                    blend = blend,
                    onPlayAll = {
                        onPlaySharedTracks(
                            blend.tracks,
                            0,
                            "Blend · ${blend.myDisplayName} + ${blend.friendDisplayName}",
                            null,
                        )
                    },
                    onPlayAt = { idx ->
                        onPlaySharedTracks(
                            blend.tracks,
                            idx,
                            "Blend · ${blend.myDisplayName} + ${blend.friendDisplayName}",
                            null,
                        )
                    },
                    onSave = { onSaveBlendPlaylist(blend) },
                    onShare = { onShareBlendInChat(blend) },
                    onDismiss = onClearBlend,
                )
            }
        }

        if (detail.publishedPlaylists.isNotEmpty()) {
            item(key = "pub_pl_hdr") {
                Text(
                    text = "PUBLIC PLAYLISTS",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.accent,
                    letterSpacing = 0.8.sp,
                )
            }
            itemsIndexed(detail.publishedPlaylists, key = { idx, pl -> "${idx}_${pl.playlistId}" }) { _, pl ->
                SocialCard(cardBg, cardBorder) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .ferricPressableScale(0.975f)
                            .clickable { onPreviewSharedPlaylist(pl.playlistId) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val pubPlReq = rememberSocialImageRequest(pl.coverUrl, 52.dp)
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (pubPlReq != null) {
                                AsyncImage(
                                    model = pubPlReq,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.accent)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pl.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${pl.trackCount} songs · ${pl.savesCount} saves · Tap to view",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            onClick = { onSaveSharedPlaylist(pl.playlistId) },
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Save")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BlendStoryCard(
    blend: FfiSocialBlendBundle,
    onPlayAll: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val targetSweep = (blend.tasteMatchPct.toFloat().coerceIn(0f, 100f) / 100f) * 360f
    var started by remember(blend.friendHandle) { mutableStateOf(false) }
    LaunchedEffect(blend.friendHandle) { started = true }
    val sweep by animateFloatAsState(
        targetValue = if (started) targetSweep else 0f,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "blend_ring_sweep",
    )

    Surface(
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, BLEND_NEON_A.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF23113A),
                            Color(0xFF14182D),
                            Color(0xFF0E2925),
                        ),
                    ),
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "FERRIC BLEND",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = BLEND_NEON_C,
                    letterSpacing = 1.2.sp,
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close Blend", tint = Color.White.copy(alpha = 0.7f))
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(modifier = Modifier.size(86.dp), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawArc(
                            color = Color.White.copy(alpha = 0.14f),
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round),
                        )
                        drawArc(
                            brush = Brush.sweepGradient(listOf(BLEND_NEON_A, BLEND_NEON_B, BLEND_NEON_C, BLEND_NEON_A)),
                            startAngle = -90f,
                            sweepAngle = sweep,
                            useCenter = false,
                            style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    Text(
                        text = "${blend.tasteMatchPct}%",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = blend.matchLevel,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = "${blend.myDisplayName} + ${blend.friendDisplayName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                    if (!blend.bondedTrack.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Bonded Song: ${blend.bondedTrack}",
                            style = MaterialTheme.typography.labelMedium,
                            color = BLEND_NEON_C,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (blend.sharedArtists.isNotEmpty()) {
                Text(
                    text = "Shared Artists: ${blend.sharedArtists.joinToString(" · ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.82f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onPlayAll,
                    colors = ButtonDefaults.buttonColors(containerColor = BLEND_NEON_C, contentColor = Color(0xFF0A1412)),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Play", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onSave,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save", color = Color.White)
                }
                OutlinedButton(
                    onClick = onShare,
                    border = BorderStroke(1.dp, BLEND_NEON_A.copy(alpha = 0.75f)),
                ) {
                    Text("Share", color = BLEND_NEON_A)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                blend.tracks.take(8).forEachIndexed { idx, track ->
                    val picker = track.pickedBy ?: "Blend"
                    val badgeCol = if (picker.equals("Both", ignoreCase = true)) BLEND_NEON_C else BLEND_NEON_A
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .clickable { onPlayAt(idx) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.68f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StatusBadge(picker, badgeCol)
                    }
                }
            }
        }
    }
}

@Composable
private fun SpotifyProfileDetailView(
    profile: FfiSpotifyPublicProfile,
    isSelfAccount: Boolean,
    myFerricHandle: String,
    cardBg: Color,
    cardBorder: Color,
    onBack: () -> Unit,
    onToggleFollow: () -> Unit,
    onChatFerric: (String) -> Unit,
    onOpenFerricProfile: (String) -> Unit,
    onPreviewPlaylist: (String) -> Unit,
    onSavePlaylist: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val matchedHandle = profile.matchedFerricHandle?.takeIf { it.isNotBlank() }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "sp_back") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.clickable(onClick = onBack),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                Text("Back to Discover", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
            }
        }
        item(key = "sp_hero") {
            SocialCard(cardBg, SPOTIFY_GREEN.copy(alpha = 0.45f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ProfileAvatarCircle(profile.displayName, profile.avatarUrl, 62.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StatusBadge(
                                if (isSelfAccount) "YOUR SPOTIFY ACCOUNT" else "SPOTIFY PROFILE",
                                SPOTIFY_GREEN,
                            )
                            if (!isSelfAccount && matchedHandle != null) {
                                StatusBadge("ON FERRIC", palette.accent)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = profile.displayName,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "${profile.followersCount} followers · ${profile.playlists.size} public playlists",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        if (!isSelfAccount) {
                            Text(
                                text = if (matchedHandle != null) {
                                    "Matched on Ferric as @$matchedHandle"
                                } else {
                                    "Not on Ferric yet · Spotify DMs only work in Spotify app"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (matchedHandle != null) palette.accent else palette.textSecondary,
                            )
                        }
                    }
                }
                if (!isSelfAccount) {
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onToggleFollow,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (profile.isFollowing) palette.elevated else SPOTIFY_GREEN,
                            contentColor = if (profile.isFollowing) palette.textPrimary else Color.Black,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (profile.isFollowing) "Following on Spotify" else "Follow on Spotify",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    if (matchedHandle != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onChatFerric(matchedHandle) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.accent,
                                    contentColor = palette.onAccent,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Chat on Ferric", fontWeight = FontWeight.SemiBold)
                            }
                            OutlinedButton(
                                onClick = { onOpenFerricProfile(matchedHandle) },
                                border = BorderStroke(1.dp, cardBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Ferric Profile", color = palette.textPrimary)
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                val handleNote = if (myFerricHandle.isNotBlank()) " — find me at @$myFerricHandle" else ""
                                val shareText = "Hey ${profile.displayName}! Join me on Ferric so we can chat, share playlists, and listen together$handleNote: https://github.com/Raflyf/Ferric/releases/latest"
                                val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(android.content.Intent.EXTRA_TEXT, shareText)
                                }
                                runCatching {
                                    (context.applicationContext as? dev.livelydesk.ferric.FerricApp)?.suppressNextResumeSplash()
                                    context.startActivity(android.content.Intent.createChooser(sendIntent, "Invite ${profile.displayName} to Ferric"))
                                }
                            },
                            border = BorderStroke(1.dp, cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, tint = palette.textPrimary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Invite to Ferric to Chat", color = palette.textPrimary)
                        }
                    }
                }
            }
        }
        if (profile.playlists.isNotEmpty()) {
            item(key = "sp_pl_hdr") {
                Text(
                    text = "PUBLIC PLAYLISTS · TAP ANY PLAYLIST TO VIEW SONGS",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = socialGreen(palette.isLight),
                    letterSpacing = 0.8.sp,
                )
            }
        }
        itemsIndexed(profile.playlists, key = { idx, pl -> "${idx}_${pl.id}" }) { _, pl ->
            SocialCard(cardBg, cardBorder) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPreviewPlaylist(pl.id) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val spPlReq = rememberSocialImageRequest(pl.coverUrl, 54.dp)
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(socialGreen(palette.isLight).copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (spPlReq != null) {
                            AsyncImage(
                                model = spPlReq,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = socialGreen(palette.isLight))
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pl.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (pl.trackCount > 0u) {
                                "${pl.trackCount} songs · Tap to view songs"
                            } else {
                                "Public playlist · Tap to view songs"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!isSelfAccount) {
                        Button(
                            onClick = { onSavePlaylist(pl.id) },
                            colors = ButtonDefaults.buttonColors(containerColor = SPOTIFY_GREEN, contentColor = Color.Black),
                        ) {
                            Text("+ Save", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Open",
                            tint = palette.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JamRoomTab(
    jam: FfiSocialJamRoom?,
    friends: List<FfiSocialProfileSummary>,
    currentTrack: FfiTrack?,
    cardBg: Color,
    cardBorder: Color,
    onCreateJam: (String, Boolean) -> Unit,
    onJoinJam: (String) -> Unit,
    onRefreshJam: () -> Unit,
    onSyncJamPush: (Boolean?) -> Unit,
    onAddCurrentToJamQueue: () -> Unit,
    onRemoveFromJamQueue: (Int) -> Unit,
    onLeaveJam: () -> Unit,
    onCopyJamCode: (String) -> Unit,
    onInviteFriend: (String, FfiSocialJamRoom) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
) {
    val palette = LocalFerricPalette.current
    var newRoomName by rememberSaveable { mutableStateOf("") }
    var guestCtrlCreate by rememberSaveable { mutableStateOf(false) }
    var joinCode by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (jam == null) {
            item(key = "jam_start_card") {
                SocialCard(cardBg, cardBorder) {
                    Text(
                        text = "Start a Ferric Jam",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Listen together across Android & Windows with a live 6-character code and collaborative queue.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = newRoomName,
                        onValueChange = { newRoomName = it },
                        label = { Text("Room name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Let guests control playback",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                        )
                        Switch(checked = guestCtrlCreate, onCheckedChange = { guestCtrlCreate = it })
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { onCreateJam(newRoomName, guestCtrlCreate) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Groups, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start Jam Room", fontWeight = FontWeight.Bold)
                    }
                }
            }
            item(key = "jam_join_card") {
                SocialCard(cardBg, cardBorder) {
                    Text(
                        text = "Join a Friend's Jam",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = joinCode,
                            onValueChange = { joinCode = it.uppercase().take(6) },
                            label = { Text("6-char Jam code") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                        )
                        Button(
                            onClick = { onJoinJam(joinCode) },
                            enabled = joinCode.trim().length == 6,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F38C7), contentColor = Color.White),
                        ) {
                            Text("Join")
                        }
                    }
                }
            }
        } else {
            item(key = "jam_active_card") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .ferricGlassSurface(
                            palette = palette,
                            cornerRadius = 20.dp,
                            tier = GlassTier.FROSTED_PANEL,
                            accentGlow = BLEND_NEON_C,
                            fallbackColor = cardBg,
                        ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = jam.roomName,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary,
                                )
                                Text(
                                    text = "Host @${jam.hostHandle} · ${jam.participantCount} listening",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                )
                            }
                            val jamMint = socialMint(palette.isLight)
                            Box(
                                modifier = Modifier
                                    .ferricGlassSurface(
                                        palette = palette,
                                        cornerRadius = 12.dp,
                                        tier = GlassTier.FROSTED_PANEL,
                                        accentGlow = jamMint,
                                        fallbackColor = jamMint.copy(alpha = 0.16f),
                                        borderColorOverride = jamMint.copy(alpha = 0.45f),
                                    )
                                    .clickable { onCopyJamCode(jam.roomCode) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = jam.roomCode,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Black,
                                        color = jamMint,
                                        letterSpacing = 2.sp,
                                    )
                                    Icon(
                                        Icons.Rounded.ContentCopy,
                                        contentDescription = "Copy Jam Code",
                                        tint = jamMint,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }

                        if (jam.title.isNotBlank()) {
                            val secs = (jam.positionMs / 1000uL).toLong()
                            val ts = "%02d:%02d".format(secs / 60L, secs % 60L)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .ferricGlassSurface(
                                        palette = palette,
                                        cornerRadius = 12.dp,
                                        tier = GlassTier.FROSTED_PANEL,
                                        accentGlow = palette.accent,
                                        fallbackColor = palette.accent.copy(alpha = 0.12f),
                                        borderColorOverride = palette.accent.copy(alpha = 0.35f),
                                    ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = palette.accent)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = jam.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${jam.artist} · $ts · ${if (jam.isPlaying) "Playing" else "Paused"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textSecondary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        if (friends.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("Quick Invite Friends", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary, fontWeight = FontWeight.Bold)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    friends.take(6).forEach { f ->
                                        StatusBadge("Invite @${f.handle}", BLEND_NEON_C, onClick = {
                                            onInviteFriend(f.handle, jam)
                                        })
                                    }
                                }
                            }
                        }

                        if (jam.isHost) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Allow guests to change track",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textPrimary,
                                )
                                Switch(
                                    checked = jam.allowGuestControl,
                                    onCheckedChange = { onSyncJamPush(it) },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (jam.isHost || jam.allowGuestControl) {
                                Button(
                                    onClick = { onSyncJamPush(null) },
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Push Mine")
                                }
                            }
                            if (jam.trackId.isNotBlank()) {
                                Button(
                                    onClick = {
                                        onPlaySharedTracks(
                                            listOf(
                                                FfiSocialSharedTrack(
                                                    trackId = jam.trackId,
                                                    title = jam.title,
                                                    artist = jam.artist,
                                                    album = jam.album,
                                                    durationMs = 0uL,
                                                    thumbnailUrl = jam.thumbnailUrl,
                                                    youtubeVideoId = null,
                                                    spotifyId = null,
                                                    pickedBy = null,
                                                ),
                                            ),
                                            0,
                                            "Ferric Jam · ${jam.roomCode}",
                                            jam.positionMs.toLong(),
                                        )
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F38C7), contentColor = Color.White),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Sync Play")
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = onRefreshJam,
                                border = BorderStroke(1.dp, cardBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Refresh", color = palette.textPrimary)
                            }
                            OutlinedButton(
                                onClick = onLeaveJam,
                                border = BorderStroke(1.dp, socialDanger(palette.isLight).copy(alpha = 0.5f)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Leave Jam", color = socialDanger(palette.isLight))
                            }
                        }
                    }
                }
            }

            item(key = "jam_queue_hdr") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "COLLABORATIVE JAM QUEUE (${jam.queue.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.accent,
                    )
                    OutlinedButton(
                        onClick = onAddCurrentToJamQueue,
                        enabled = currentTrack != null,
                        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.6f)),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Current", color = palette.accent)
                    }
                }
            }

            if (jam.queue.isEmpty()) {
                item(key = "jam_q_empty") {
                    Text(
                        text = "Queue is empty. Tap \"Add Current\" so everyone in the Jam sees your song pick.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            } else {
                itemsIndexed(jam.queue, key = { idx, t -> "${idx}_${t.trackId}" }) { idx, track ->
                    SocialCard(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onClick = {
                            onPlaySharedTracks(jam.queue, idx, "Jam Queue · ${jam.roomCode}", null)
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = track.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            StatusBadge(track.pickedBy ?: "Guest", BLEND_NEON_C)
                            if (jam.isHost || jam.allowGuestControl) {
                                IconButton(
                                    onClick = { onRemoveFromJamQueue(idx) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove from queue",
                                        tint = socialDanger(palette.isLight),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MyProfileAndPrivacyTab(
    social: SocialUiState,
    myPlaylists: List<FfiPlaylist>,
    mySpotifyUserId: String = "",
    mySpotifyUserName: String = "",
    myYtmUserName: String = "",
    cardBg: Color,
    cardBorder: Color,
    onUpdateProfile: (FfiSocialUpdateProfileRequest) -> Unit,
    onPublishPlaylist: (String) -> Unit,
    onPreviewLocalPlaylist: (String) -> Unit,
    onUnpublishPlaylist: (String) -> Unit,
    onOpenMessages: () -> Unit,
    onOpenFriends: () -> Unit,
    onOpenFollowList: (Boolean, String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val haptic = LocalHapticFeedback.current
    val prof = social.myProfile?.profile
    var handle by remember(prof?.handle) { mutableStateOf(prof?.handle.orEmpty()) }
    var displayName by remember(prof?.displayName) { mutableStateOf(prof?.displayName.orEmpty()) }
    var bio by remember(prof?.bio) { mutableStateOf(prof?.bio.orEmpty()) }
    var spotifyUserId by remember(prof?.spotifyUserId) { mutableStateOf(prof?.spotifyUserId.orEmpty()) }
    val isPublic = prof?.isPublic ?: true
    val shareActivity = prof?.shareActivity ?: true
    val privateSession = prof?.privateSessionActive ?: false
    val myOwnerAccount = social.myProfile?.profile?.ownerAccount.orEmpty()
    val publishedList = social.myProfile?.publishedPlaylists.orEmpty()
    val publishedById = remember(publishedList) { publishedList.associateBy { it.playlistId } }
    val publishedByTitle = remember(publishedList) { publishedList.associateBy { it.title.trim().lowercase() } }
    val publishable = remember(myPlaylists) { myPlaylists.filter { it.trackCount > 0u } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "my_stats_bar") {
            if (prof != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SocialCard(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenFriends,
                    ) {
                        Text(
                            text = "${social.friends.size}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Black,
                            color = socialMint(palette.isLight),
                        )
                        Text("Friends", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                    }
                    SocialCard(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenFollowList(true, "My Followers") },
                    ) {
                        Text(
                            text = "${prof.followersCount}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Black,
                            color = palette.accent,
                        )
                        Text("Followers", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                    }
                    SocialCard(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenFollowList(false, "Following") },
                    ) {
                        Text(
                            text = "${prof.followingCount}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Black,
                            color = palette.accent,
                        )
                        Text("Following", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                    }
                }
            }
        }

        item(key = "profile_editor") {
            SocialCard(cardBg, cardBorder) {
                Text(
                    text = "PROFILE & PRIVACY",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.accent,
                    letterSpacing = 0.8.sp,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = handle,
                    onValueChange = { handle = it },
                    label = { Text("@handle (3-24 lowercase/digits/_)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                )
                val cleanSpName = mySpotifyUserName.trim()
                val cleanYtmName = myYtmUserName.trim()
                val canSaveSync = prof != null && handle.trim().length >= 3
                val isSpotifyPrimary = social.myProfile?.profile?.authProvider == "spotify"
                if (cleanSpName.isNotEmpty() || cleanYtmName.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (cleanSpName.isNotEmpty()) {
                            OutlinedButton(
                                enabled = canSaveSync,
                                onClick = {
                                    displayName = cleanSpName
                                    val resolvedSpUid = if (isSpotifyPrimary) {
                                        if (spotifyUserId.isBlank() && mySpotifyUserId.isNotBlank()) {
                                            spotifyUserId = mySpotifyUserId
                                        }
                                        spotifyUserId.trim().ifBlank { mySpotifyUserId.trim() }
                                    } else {
                                        spotifyUserId.trim()
                                    }
                                    onUpdateProfile(
                                        FfiSocialUpdateProfileRequest(
                                            handle = handle.trim(),
                                            displayName = cleanSpName,
                                            bio = bio.trim(),
                                            avatarUrl = null,
                                            spotifyUserId = resolvedSpUid,
                                            isPublic = null,
                                            shareActivity = null,
                                            privateSession = null,
                                        ),
                                    )
                                },
                                border = BorderStroke(1.dp, socialGreen(palette.isLight).copy(alpha = 0.65f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Sync, contentDescription = null, tint = socialGreen(palette.isLight), modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "Sync Spotify",
                                    color = socialGreen(palette.isLight),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (cleanYtmName.isNotEmpty()) {
                            val ytmSyncTint = adaptSocialSemanticColor(Color(0xFFFF4D4F), palette.isLight)
                            OutlinedButton(
                                enabled = canSaveSync,
                                onClick = {
                                    displayName = cleanYtmName
                                    onUpdateProfile(
                                        FfiSocialUpdateProfileRequest(
                                            handle = handle.trim(),
                                            displayName = cleanYtmName,
                                            bio = bio.trim(),
                                            avatarUrl = null,
                                            spotifyUserId = spotifyUserId.trim(),
                                            isPublic = null,
                                            shareActivity = null,
                                            privateSession = null,
                                        ),
                                    )
                                },
                                border = BorderStroke(1.dp, ytmSyncTint.copy(alpha = 0.65f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Sync, contentDescription = null, tint = ytmSyncTint, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "Sync YTM",
                                    color = ytmSyncTint,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = bio,
                    onValueChange = { bio = it },
                    label = { Text("Bio") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                    colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = spotifyUserId,
                    onValueChange = { spotifyUserId = it },
                    label = { Text("Linked Spotify User ID (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                )
                Spacer(Modifier.height(12.dp))
                PrivacyToggleRow(
                    title = "Public Profile",
                    subtitle = "Allow friends to search, follow, and see your Online status",
                    checked = isPublic,
                    enabled = prof != null,
                    onCheckedChange = { next ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onUpdateProfile(
                            FfiSocialUpdateProfileRequest(
                                handle = null,
                                displayName = null,
                                bio = null,
                                avatarUrl = null,
                                spotifyUserId = null,
                                isPublic = next,
                                shareActivity = null,
                                privateSession = null,
                            ),
                        )
                    },
                )
                PrivacyToggleRow(
                    title = "Share Listening Activity",
                    subtitle = "Show what you're listening to in Friend Activity — Online status stays visible",
                    checked = shareActivity,
                    enabled = prof != null,
                    onCheckedChange = { next ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onUpdateProfile(
                            FfiSocialUpdateProfileRequest(
                                handle = null,
                                displayName = null,
                                bio = null,
                                avatarUrl = null,
                                spotifyUserId = null,
                                isPublic = null,
                                shareActivity = next,
                                privateSession = null,
                            ),
                        )
                    },
                )
                PrivacyToggleRow(
                    title = "Private Session (6 hours)",
                    subtitle = "Hide Online status and listening activity temporarily — auto-expires after 6h",
                    checked = privateSession,
                    enabled = prof != null,
                    onCheckedChange = { next ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onUpdateProfile(
                            FfiSocialUpdateProfileRequest(
                                handle = null,
                                displayName = null,
                                bio = null,
                                avatarUrl = null,
                                spotifyUserId = null,
                                isPublic = null,
                                shareActivity = null,
                                privateSession = next,
                            ),
                        )
                    },
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    enabled = canSaveSync,
                    onClick = {
                        onUpdateProfile(
                            FfiSocialUpdateProfileRequest(
                                handle = handle.trim(),
                                displayName = displayName.trim(),
                                bio = bio.trim(),
                                avatarUrl = null,
                                spotifyUserId = spotifyUserId.trim(),
                                isPublic = null,
                                shareActivity = null,
                                privateSession = null,
                            ),
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save Profile & Privacy", fontWeight = FontWeight.Bold)
                }
            }
        }

        item(key = "publish_pl_hdr") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "PUBLISH PLAYLISTS TO YOUR PROFILE & CHAT",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.accent,
                    letterSpacing = 0.8.sp,
                )
                Text(
                    text = "Publishing uploads up to 250 songs to your public Ferric profile so friends can save it in 1 tap, and lets you send it as a card inside Messages.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }

        if (publishable.isEmpty()) {
            item(key = "no_pub_pls") {
                Text(
                    text = "Create or sync a playlist first, then publish it here so friends can save it or you can share it in chat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        } else {
            itemsIndexed(publishable, key = { idx, pl -> "${idx}_${pl.id}" }) { _, pl ->
                val expectedHashId = remember(myOwnerAccount, pl.id, pl.name) {
                    computeSocialPublishedPlaylistId(myOwnerAccount, pl.id, pl.name)
                }
                val pub = publishedById[pl.id]
                    ?: expectedHashId?.let { publishedById[it] }
                    ?: publishedByTitle[pl.name.trim().lowercase()]
                SocialCard(cardBg, cardBorder) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .ferricPressableScale(0.975f)
                                .clickable { onPreviewLocalPlaylist(pl.id) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val myPlReq = rememberSocialImageRequest(pl.thumbnailUrl, 46.dp)
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (myPlReq != null) {
                                    AsyncImage(
                                        model = myPlReq,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.accent)
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = pl.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (pub != null) {
                                        "${pl.trackCount} songs · Published (${pub.savesCount} saves) · Tap to view"
                                    } else {
                                        "${pl.trackCount} songs · Private · Tap to view"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (pub != null) palette.accent else palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "View songs",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (pub != null) {
                                OutlinedButton(
                                    onClick = onOpenMessages,
                                    border = BorderStroke(1.dp, socialMint(palette.isLight).copy(alpha = 0.7f)),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.ferricPressableScale(0.94f),
                                ) {
                                    Text("Share", color = socialMint(palette.isLight), style = MaterialTheme.typography.labelSmall)
                                }
                                OutlinedButton(
                                    onClick = { onUnpublishPlaylist(pub.playlistId) },
                                    border = BorderStroke(1.dp, socialDanger(palette.isLight).copy(alpha = 0.6f)),
                                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                                    modifier = Modifier.ferricPressableScale(0.94f),
                                ) {
                                    Text("Unpublish", color = socialDanger(palette.isLight), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            OutlinedButton(
                                onClick = { onPublishPlaylist(pl.id) },
                                border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.7f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.ferricPressableScale(0.94f),
                            ) {
                                Text(if (pub != null) "Update" else "Publish", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun computeSocialPublishedPlaylistId(
    ownerAccount: String,
    rawPlaylistId: String,
    title: String,
): String? {
    val owner = ownerAccount.trim()
    if (owner.isEmpty()) return null
    val keyPart = rawPlaylistId.trim().take(64).ifEmpty { title.trim().take(120) }
    if (keyPart.isEmpty()) return null
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$owner:$keyPart".toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(20)
    sb.append("fpl_")
    for (i in 0 until 8) {
        val b = digest[i].toInt() and 0xFF
        sb.append("0123456789abcdef"[b ushr 4])
        sb.append("0123456789abcdef"[b and 0x0F])
    }
    return sb.toString()
}

@Composable
private fun FilterPill(
    text: String,
    selected: Boolean,
    cardBg: Color,
    cardBorder: Color,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val bg by animateColorAsState(
        targetValue = when {
            selected -> palette.accent
            else -> cardBg
        },
        animationSpec = tween(durationMillis = 280, easing = FerricEaseOut),
        label = "filter_pill_bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) palette.onAccent else palette.textPrimary,
        animationSpec = tween(durationMillis = 260, easing = FerricEaseOut),
        label = "filter_pill_fg",
    )
    Box(
        modifier = Modifier
            .ferricPressableScale(0.94f)
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 999.dp,
                tier = GlassTier.FROSTED_PANEL,
                accentGlow = if (selected) palette.accent else Color.Unspecified,
                fallbackColor = bg,
            )
            .then(
                if (palette.isLiquidGlass && selected) {
                    Modifier.background(bg, RoundedCornerShape(999.dp))
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun ComposerChip(
    label: String,
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val safeTint = adaptSocialSemanticColor(tint, palette.isLight)
    Box(
        modifier = Modifier
            .ferricPressableScale(0.94f)
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 999.dp,
                tier = GlassTier.FROSTED_PANEL,
                accentGlow = safeTint,
                fallbackColor = safeTint.copy(alpha = 0.14f),
            )
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, contentDescription = null, tint = safeTint, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = safeTint)
        }
    }
}

@Composable
private fun SocialHeaderRefreshButton(
    isLoading: Boolean,
    cardBg: Color,
    onRefreshAll: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val headerHaptic = LocalHapticFeedback.current
    val refreshSpinState = if (isLoading) {
        val inf = rememberInfiniteTransition(label = "social_refresh_spin")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "social_refresh_angle",
        )
    } else {
        null
    }
    Box(
        modifier = Modifier
            .size(38.dp)
            .ferricPressableScale(0.88f)
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 999.dp,
                tier = GlassTier.HERO_LENS,
                accentGlow = if (isLoading) palette.accent else Color.Unspecified,
                fallbackColor = cardBg,
            )
            .clickable {
                headerHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onRefreshAll()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "Refresh Social",
            tint = if (isLoading) palette.accent else palette.textPrimary,
            modifier = Modifier
                .size(19.dp)
                .graphicsLayer { rotationZ = refreshSpinState?.value ?: 0f },
        )
    }
}

@Composable
private fun PrivacyToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalFerricPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ProfileAvatarCircle(
    displayName: String,
    avatarUrl: String?,
    sizeDp: androidx.compose.ui.unit.Dp,
) {
    val palette = LocalFerricPalette.current
    var imageLoaded by remember(avatarUrl) { mutableStateOf(false) }
    val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "F"
    Box(
        modifier = Modifier
            .size(sizeDp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    listOf(palette.accent.copy(alpha = 0.85f), BLEND_NEON_B.copy(alpha = 0.85f)),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageLoaded) {
            Text(
                text = initial,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Black,
                color = Color.White,
            )
        }
        val avatarReq = rememberSocialImageRequest(avatarUrl, sizeDp)
        if (avatarReq != null) {
            AsyncImage(
                model = avatarReq,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onLoading = { imageLoaded = false },
                onError = { imageLoaded = false },
                onSuccess = { imageLoaded = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun StatusBadge(text: String, color: Color, onClick: (() -> Unit)? = null) {
    val palette = LocalFerricPalette.current
    val safeColor = adaptSocialSemanticColor(color, palette.isLight)
    val badgeBg = if (palette.isLight) {
        Color(0xD9F4F6FA)
    } else {
        Color(0xA60E111A)
    }
    val mod = Modifier
        .then(if (onClick != null) Modifier.ferricPressableScale(0.94f) else Modifier)
        .clip(CircleShape)
        .background(badgeBg)
        .border(1.dp, safeColor.copy(alpha = if (palette.isLight) 0.55f else 0.62f), CircleShape)
        .then(
            if (onClick != null) {
                Modifier
                    .heightIn(min = 32.dp)
                    .clickable(onClick = onClick)
            } else {
                Modifier
            },
        )
    Box(
        modifier = mod,
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = safeColor,
            modifier = Modifier.padding(
                horizontal = if (onClick != null) 11.dp else 8.dp,
                vertical = if (onClick != null) 6.dp else 3.dp,
            ),
        )
    }
}

@Composable
private fun SocialCard(
    cardBg: Color,
    cardBorder: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val clickMod = if (onClick != null) {
        Modifier
            .ferricPressableScale(0.975f)
            .clickable(onClick = onClick)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(durationMillis = 320, easing = FerricEaseOut))
            .then(clickMod)
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 18.dp,
                tier = GlassTier.FROSTED_PANEL,
                fallbackColor = cardBg,
            )
            .then(
                if (!palette.isLiquidGlass && cardBorder != palette.border) {
                    Modifier.border(1.dp, cardBorder, RoundedCornerShape(18.dp))
                } else {
                    Modifier
                },
            ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            content()
        }
    }
}

@Composable
private fun socialFieldColors(
    textColor: Color,
    mutedColor: Color,
    accentColor: Color,
    borderColor: Color,
) = OutlinedTextFieldDefaults.colors(
    focusedTextColor = textColor,
    unfocusedTextColor = textColor,
    focusedBorderColor = accentColor,
    unfocusedBorderColor = borderColor,
    focusedLabelColor = accentColor,
    unfocusedLabelColor = mutedColor,
    focusedContainerColor = if (LocalFerricPalette.current.isLiquidGlass) {
        if (LocalFerricPalette.current.isLight) Color.White.copy(alpha = 0.56f) else Color.White.copy(alpha = 0.08f)
    } else {
        Color.Transparent
    },
    unfocusedContainerColor = if (LocalFerricPalette.current.isLiquidGlass) {
        if (LocalFerricPalette.current.isLight) Color.White.copy(alpha = 0.40f) else Color.White.copy(alpha = 0.05f)
    } else {
        Color.Transparent
    },
    cursorColor = accentColor,
)

@Composable
private fun SocialStaticBackdropLayer(
    socialBackdrop: FerricBackdropState,
    isLiquidGlass: Boolean,
    isLight: Boolean,
    accent: Color,
    surfaceBg: Color,
    headerGlowBrush: Brush,
    customBgImagePath: String?,
    customBgDim: Float,
    customBgBlur: Float,
    customBgScale: Float,
    customBgOffsetX: Float,
    customBgOffsetY: Float,
    onLoaded: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .ferricBackdropSource(socialBackdrop, enabled = isLiquidGlass),
    ) {
        if (!customBgImagePath.isNullOrBlank()) {
            FerricCustomPhotoBackdrop(
                imagePath = customBgImagePath,
                dim = customBgDim,
                blur = customBgBlur,
                scale = customBgScale,
                offsetX = customBgOffsetX,
                offsetY = customBgOffsetY,
                isLight = isLight,
                onLoaded = onLoaded,
            )
        } else if (isLiquidGlass) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val orbAlpha = if (isLight) 0.24f else 0.30f
                        val c1 = androidx.compose.ui.geometry.Offset(size.width * 0.16f, size.height * 0.10f)
                        val r1 = (size.width * 0.78f).coerceAtLeast(1f)
                        val b1 = Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = orbAlpha), Color.Transparent),
                            center = c1,
                            radius = r1,
                        )
                        val c2 = androidx.compose.ui.geometry.Offset(size.width * 0.88f, size.height * 0.36f)
                        val r2 = (size.width * 0.72f).coerceAtLeast(1f)
                        val b2 = Brush.radialGradient(
                            colors = listOf(BLEND_NEON_B.copy(alpha = orbAlpha * 0.72f), Color.Transparent),
                            center = c2,
                            radius = r2,
                        )
                        val c3 = androidx.compose.ui.geometry.Offset(size.width * 0.24f, size.height * 0.82f)
                        val r3 = (size.width * 0.76f).coerceAtLeast(1f)
                        val b3 = Brush.radialGradient(
                            colors = listOf(BLEND_NEON_C.copy(alpha = orbAlpha * 0.52f), Color.Transparent),
                            center = c3,
                            radius = r3,
                        )
                        onDrawBehind {
                            drawRect(color = surfaceBg)
                            drawCircle(brush = b1, center = c1, radius = r1)
                            drawCircle(brush = b2, center = c2, radius = r2)
                            drawCircle(brush = b3, center = c3, radius = r3)
                        }
                    },
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(headerGlowBrush),
            )
        }
    }
}
