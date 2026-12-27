package dev.livelydesk.ferric.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.livelydesk.ferric.core.SocialUiState
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import uniffi.ferric_mobile_ffi.FfiPlaylist
import uniffi.ferric_mobile_ffi.FfiSocialBlendBundle
import uniffi.ferric_mobile_ffi.FfiSocialFeedItem
import uniffi.ferric_mobile_ffi.FfiSocialJamRoom
import uniffi.ferric_mobile_ffi.FfiSocialMessageItem
import uniffi.ferric_mobile_ffi.FfiSocialProfileDetail
import uniffi.ferric_mobile_ffi.FfiSocialProfileSummary
import uniffi.ferric_mobile_ffi.FfiSocialSendMessageRequest
import uniffi.ferric_mobile_ffi.FfiSocialSharedTrack
import uniffi.ferric_mobile_ffi.FfiSocialUpdateProfileRequest
import uniffi.ferric_mobile_ffi.FfiSpotifyPublicProfile
import uniffi.ferric_mobile_ffi.FfiTrack

private enum class SocialTab(val label: String, val icon: ImageVector) {
    ACTIVITY("Activity", Icons.Rounded.GraphicEq),
    DISCOVER("Discover", Icons.Rounded.PersonSearch),
    JAM("Jam Room", Icons.Rounded.Groups),
    PROFILE("Profile", Icons.Rounded.AccountCircle),
}

private val SPOTIFY_GREEN = Color(0xFF1DB954)
private val BLEND_NEON_A = Color(0xFFFF3E7F)
private val BLEND_NEON_B = Color(0xFF7B61FF)
private val BLEND_NEON_C = Color(0xFF00E5A0)
private val PRIVATE_VIOLET = Color(0xFFA78BFA)

/**
 * Full-screen Ferric Social Hub matching Spotify 2026 social capabilities across both
 * Ferric Social Native (Supabase — Spotify, YTM & Guest users) and Spotify-Native APIs:
 * - Friend Activity ("Listening Now") with 1-tap Play Along
 * - Music-first Direct Messages, Song Drops & clickable Jam Invites
 * - Unified Discover & Search (`@handle`, name, or `open.spotify.com/user/<id>`)
 * - Public Profile Inspector with tappable Followers/Following, Public Playlists & Ferric Blend (%)
 * - Synchronized Ferric Jam Listening Rooms with Host Controls & collaborative shared queue
 * - Granular Privacy Controls including 6-hour auto-expiring Private Session
 */
@Composable
fun SocialSheet(
    social: SocialUiState,
    currentTrack: FfiTrack?,
    myPlaylists: List<FfiPlaylist>,
    onRefreshAll: () -> Unit,
    onUpdateProfile: (FfiSocialUpdateProfileRequest) -> Unit,
    onSearchProfiles: (String) -> Unit,
    onLookupSpotifyProfile: (String) -> Unit,
    onOpenProfile: (String) -> Unit,
    onClearSelectedProfile: () -> Unit,
    onToggleFollow: (String, Boolean) -> Unit,
    onToggleSpotifyFollow: (String, Boolean) -> Unit,
    onLoadFollowList: (String?, Boolean, String) -> Unit,
    onCloseFollowList: () -> Unit,
    onPublishPlaylist: (String) -> Unit,
    onSaveSharedPlaylist: (String) -> Unit,
    onFollowAndImportSpotifyPlaylist: (String) -> Unit,
    onCreateBlend: (String) -> Unit,
    onClearBlend: () -> Unit,
    onSaveBlendPlaylist: (FfiSocialBlendBundle) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onSendMessage: (FfiSocialSendMessageRequest) -> Unit,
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
    var activeTabIdx by rememberSaveable { mutableIntStateOf(0) }
    val activeTab = SocialTab.entries[activeTabIdx.coerceIn(0, SocialTab.entries.lastIndex)]
    var messageRecipientPrefill by rememberSaveable { mutableStateOf("") }

    val surfaceBg = if (palette.isLight) {
        palette.surface.copy(alpha = 0.99f)
    } else {
        Color(0xFF0A0B11)
    }
    val cardBg = if (palette.isLight) {
        palette.surface.copy(alpha = 0.94f)
    } else {
        Color(0xFF141622)
    }
    val cardBorder = palette.border.copy(alpha = if (palette.isLight) 0.55f else 0.45f)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = surfaceBg,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top editorial header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Ferric Social",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                        if (social.myProfile?.profile?.privateSessionActive == true) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = PRIVATE_VIOLET.copy(alpha = 0.18f),
                                border = BorderStroke(1.dp, PRIVATE_VIOLET.copy(alpha = 0.5f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = PRIVATE_VIOLET,
                                        modifier = Modifier.size(11.dp),
                                    )
                                    Text(
                                        text = "Private 6h",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PRIVATE_VIOLET,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                    val me = social.myProfile?.profile
                    Text(
                        text = if (me != null) {
                            "@${me.handle} · ${me.followersCount} followers · ${me.followingCount} following"
                        } else {
                            "Connecting your social profile..."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onRefreshAll) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh Social",
                        tint = palette.textPrimary,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Social",
                        tint = palette.textPrimary,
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

            // 4-tab pill bar
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(SocialTab.entries) { idx, tab ->
                    val selected = idx == activeTabIdx
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) palette.accent else cardBg,
                        border = BorderStroke(1.dp, if (selected) palette.accent else cardBorder),
                        modifier = Modifier.clickable { activeTabIdx = idx },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = if (selected) Color.White else palette.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else palette.textPrimary,
                            )
                        }
                    }
                }
            }

            // Tab content
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                modifier = Modifier.weight(1f),
                label = "social_tab_content",
            ) { tab ->
                when (tab) {
                    SocialTab.ACTIVITY -> ActivityAndMessagesTab(
                        social = social,
                        currentTrack = currentTrack,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        recipientPrefill = messageRecipientPrefill,
                        onRecipientPrefillChange = { messageRecipientPrefill = it },
                        onPlaySharedTracks = onPlaySharedTracks,
                        onOpenProfile = { handle ->
                            activeTabIdx = SocialTab.DISCOVER.ordinal
                            onOpenProfile(handle)
                        },
                        onSendMessage = onSendMessage,
                        onJoinJamCode = { code ->
                            activeTabIdx = SocialTab.JAM.ordinal
                            onJoinJam(code)
                        },
                        onToast = onToast,
                    )

                    SocialTab.DISCOVER -> DiscoverAndProfilesTab(
                        social = social,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onSearchProfiles = onSearchProfiles,
                        onLookupSpotifyProfile = onLookupSpotifyProfile,
                        onOpenProfile = onOpenProfile,
                        onClearSelectedProfile = onClearSelectedProfile,
                        onToggleFollow = onToggleFollow,
                        onToggleSpotifyFollow = onToggleSpotifyFollow,
                        onLoadFollowList = onLoadFollowList,
                        onCloseFollowList = onCloseFollowList,
                        onSaveSharedPlaylist = onSaveSharedPlaylist,
                        onFollowAndImportSpotifyPlaylist = onFollowAndImportSpotifyPlaylist,
                        onCreateBlend = onCreateBlend,
                        onClearBlend = onClearBlend,
                        onSaveBlendPlaylist = onSaveBlendPlaylist,
                        onPlaySharedTracks = onPlaySharedTracks,
                        onDropSongToHandle = { handle ->
                            messageRecipientPrefill = handle
                            activeTabIdx = SocialTab.ACTIVITY.ordinal
                        },
                    )

                    SocialTab.JAM -> JamRoomTab(
                        jam = social.activeJam,
                        currentTrack = currentTrack,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onCreateJam = onCreateJam,
                        onJoinJam = onJoinJam,
                        onRefreshJam = onRefreshJam,
                        onSyncJamPush = onSyncJamPush,
                        onAddCurrentToJamQueue = onAddCurrentToJamQueue,
                        onLeaveJam = onLeaveJam,
                        onCopyJamCode = onCopyJamCode,
                        onPlaySharedTracks = onPlaySharedTracks,
                    )

                    SocialTab.PROFILE -> MyProfileAndPrivacyTab(
                        social = social,
                        myPlaylists = myPlaylists,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onUpdateProfile = onUpdateProfile,
                        onPublishPlaylist = onPublishPlaylist,
                        onLoadFollowList = { followers, title ->
                            activeTabIdx = SocialTab.DISCOVER.ordinal
                            onLoadFollowList(null, followers, title)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ActivityAndMessagesTab(
    social: SocialUiState,
    currentTrack: FfiTrack?,
    cardBg: Color,
    cardBorder: Color,
    recipientPrefill: String,
    onRecipientPrefillChange: (String) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onOpenProfile: (String) -> Unit,
    onSendMessage: (FfiSocialSendMessageRequest) -> Unit,
    onJoinJamCode: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    var noteText by rememberSaveable { mutableStateOf("") }
    val pulseTransition = rememberInfiniteTransition(label = "live_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "live_pulse_alpha",
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
                        text = "Follow friends in the Discover tab to see what they are listening to live across Ferric and Spotify, then tap Play Along.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
        } else {
            items(
                items = social.feed,
                key = { "${it.source}:${it.ownerAccount}:${it.trackId}:${it.updatedAt}" },
            ) { item ->
                FriendActivityCard(
                    item = item,
                    pulseAlpha = pulseAlpha,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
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
                    onOpenProfile = {
                        if (item.source != "spotify" && item.handle.isNotBlank()) {
                            onOpenProfile(item.handle)
                        }
                    },
                )
            }
        }

        item(key = "msg_composer") {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "SONG DROPS & JAM INVITES",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = palette.accent,
                letterSpacing = 0.8.sp,
            )
            Spacer(Modifier.height(8.dp))
            SocialCard(cardBg, cardBorder) {
                OutlinedTextField(
                    value = recipientPrefill,
                    onValueChange = onRecipientPrefillChange,
                    label = { Text("Friend @handle") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text("Note (optional when dropping song or Jam)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = socialFieldColors(palette.textPrimary, palette.textSecondary, palette.accent, cardBorder),
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            if (recipientPrefill.trim().isEmpty()) {
                                onToast("Enter a friend's @handle first")
                            } else if (currentTrack == null) {
                                onToast("Play a song first to drop it")
                            } else {
                                onSendMessage(
                                    FfiSocialSendMessageRequest(
                                        recipientHandle = recipientPrefill.trim(),
                                        body = noteText.trim(),
                                        trackId = currentTrack.id,
                                        trackTitle = currentTrack.title,
                                        trackArtist = currentTrack.artist,
                                        trackThumbnailUrl = currentTrack.thumbnailUrl,
                                        jamRoomCode = null,
                                    ),
                                )
                                noteText = ""
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Drop Song", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            if (recipientPrefill.trim().isEmpty() || noteText.trim().isEmpty()) {
                                onToast("Enter @handle and message text")
                            } else {
                                onSendMessage(
                                    FfiSocialSendMessageRequest(
                                        recipientHandle = recipientPrefill.trim(),
                                        body = noteText.trim(),
                                        trackId = null,
                                        trackTitle = null,
                                        trackArtist = null,
                                        trackThumbnailUrl = null,
                                        jamRoomCode = null,
                                    ),
                                )
                                noteText = ""
                            }
                        },
                        border = BorderStroke(1.dp, cardBorder),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    if (social.activeJam != null) {
                        OutlinedButton(
                            onClick = {
                                if (recipientPrefill.trim().isEmpty()) {
                                    onToast("Enter a friend's @handle first")
                                } else {
                                    onSendMessage(
                                        FfiSocialSendMessageRequest(
                                            recipientHandle = recipientPrefill.trim(),
                                            body = noteText.trim().ifEmpty { "Join my Jam: ${social.activeJam.roomName}" },
                                            trackId = null,
                                            trackTitle = null,
                                            trackArtist = null,
                                            trackThumbnailUrl = null,
                                            jamRoomCode = social.activeJam.roomCode,
                                        ),
                                    )
                                    noteText = ""
                                }
                            },
                            border = BorderStroke(1.dp, BLEND_NEON_C.copy(alpha = 0.65f)),
                        ) {
                            Text("Jam", color = BLEND_NEON_C)
                        }
                    }
                }
            }
        }

        if (social.messages.isEmpty()) {
            item(key = "msgs_empty") {
                Text(
                    text = "No song drops or Jam invites yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        } else {
            items(items = social.messages, key = { it.id }) { msg ->
                MessageCard(
                    msg = msg,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    onPlayDrop = {
                        val tid = msg.trackId ?: return@MessageCard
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
                    onJoinJam = { code -> onJoinJamCode(code) },
                )
            }
        }
    }
}

@Composable
private fun FriendActivityCard(
    item: FfiSocialFeedItem,
    pulseAlpha: Float,
    cardBg: Color,
    cardBorder: Color,
    onPlay: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val isSpotify = item.source == "spotify"
    SocialCard(cardBg, cardBorder) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.accent.copy(alpha = 0.18f))
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                if (!item.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = item.thumbnailUrl,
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
                        StatusBadge("LIVE", Color(0xFF22C55E).copy(alpha = pulseAlpha))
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
            Surface(
                shape = CircleShape,
                color = palette.accent.copy(alpha = 0.16f),
                modifier = Modifier
                    .size(38.dp)
                    .clickable(onClick = onPlay),
            ) {
                Box(contentAlignment = Alignment.Center) {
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
}

@Composable
private fun MessageCard(
    msg: FfiSocialMessageItem,
    cardBg: Color,
    cardBorder: Color,
    onPlayDrop: () -> Unit,
    onJoinJam: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    SocialCard(cardBg, cardBorder) {
        Text(
            text = if (msg.isMine) "To @${msg.recipientHandle}" else "From @${msg.senderHandle}",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = if (msg.isMine) palette.textSecondary else palette.accent,
        )
        if (msg.body.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = msg.body,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textPrimary,
            )
        }
        val dropTitle = msg.trackTitle
        if (!msg.trackId.isNullOrBlank() && !dropTitle.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.accent.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onPlayDrop),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = palette.accent)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = dropTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = msg.trackArtist.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = "Play",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.accent,
                    )
                }
            }
        }
        val jamCode = msg.jamRoomCode?.takeIf { it.length == 6 }
        if (jamCode != null) {
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onJoinJam(jamCode) },
                colors = ButtonDefaults.buttonColors(containerColor = BLEND_NEON_B),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Join Jam · $jamCode")
            }
        }
    }
}

@Composable
private fun DiscoverAndProfilesTab(
    social: SocialUiState,
    cardBg: Color,
    cardBorder: Color,
    onSearchProfiles: (String) -> Unit,
    onLookupSpotifyProfile: (String) -> Unit,
    onOpenProfile: (String) -> Unit,
    onClearSelectedProfile: () -> Unit,
    onToggleFollow: (String, Boolean) -> Unit,
    onToggleSpotifyFollow: (String, Boolean) -> Unit,
    onLoadFollowList: (String?, Boolean, String) -> Unit,
    onCloseFollowList: () -> Unit,
    onSaveSharedPlaylist: (String) -> Unit,
    onFollowAndImportSpotifyPlaylist: (String) -> Unit,
    onCreateBlend: (String) -> Unit,
    onClearBlend: () -> Unit,
    onSaveBlendPlaylist: (FfiSocialBlendBundle) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onDropSongToHandle: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    var searchQuery by rememberSaveable { mutableStateOf("") }

    // Sub-screen 1: Browsable Followers / Following list
    if (social.followListTitle != null) {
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
                        text = social.followListTitle,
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
                items(social.followListProfiles, key = { it.ownerAccount }) { prof ->
                    ProfileSummaryRowCard(prof, cardBg, cardBorder) { onOpenProfile(prof.handle) }
                }
            }
        }
        return
    }

    // Sub-screen 2: Selected Ferric Profile (with Blend Card & Public Playlists)
    val selected = social.selectedProfile
    if (selected != null) {
        FerricProfileDetailView(
            detail = selected,
            blend = social.activeBlend,
            cardBg = cardBg,
            cardBorder = cardBorder,
            onBack = onClearSelectedProfile,
            onToggleFollow = { onToggleFollow(selected.profile.handle, !selected.profile.isFollowing) },
            onLoadFollowList = { followers, title ->
                onLoadFollowList(selected.profile.handle, followers, title)
            },
            onCreateBlend = { onCreateBlend(selected.profile.handle) },
            onClearBlend = onClearBlend,
            onSaveBlendPlaylist = onSaveBlendPlaylist,
            onSaveSharedPlaylist = onSaveSharedPlaylist,
            onPlaySharedTracks = onPlaySharedTracks,
            onDropSong = { onDropSongToHandle(selected.profile.handle) },
        )
        return
    }

    // Sub-screen 3: Selected Spotify Native User Profile
    val spProf = social.spotifyProfile
    if (spProf != null) {
        SpotifyProfileDetailView(
            profile = spProf,
            cardBg = cardBg,
            cardBorder = cardBorder,
            onBack = onClearSelectedProfile,
            onToggleFollow = { onToggleSpotifyFollow(spProf.userId, !spProf.isFollowing) },
            onSavePlaylist = onFollowAndImportSpotifyPlaylist,
        )
        return
    }

    // Main Discover Search + Directory
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "discover_search") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search @handle, name, or open.spotify.com/user/<id>") },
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
                    onClick = { onLookupSpotifyProfile(searchQuery) },
                    border = BorderStroke(1.dp, SPOTIFY_GREEN.copy(alpha = 0.65f)),
                ) {
                    Text("Spotify Profile", color = SPOTIFY_GREEN)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onLoadFollowList(null, true, "My Followers") },
                    border = BorderStroke(1.dp, cardBorder),
                ) {
                    Text("My Followers", color = palette.textPrimary)
                }
                OutlinedButton(
                    onClick = { onLoadFollowList(null, false, "Following") },
                    border = BorderStroke(1.dp, cardBorder),
                ) {
                    Text("Following", color = palette.textPrimary)
                }
            }
        }

        item(key = "discover_lbl") {
            Text(
                text = social.searchLabel.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = palette.textSecondary,
                letterSpacing = 0.7.sp,
            )
        }

        if (social.searchResults.isEmpty()) {
            item(key = "discover_empty") {
                Text(
                    text = "No matching public profiles yet. Try searching a @handle or paste any open.spotify.com/user/<id> link.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        } else {
            items(social.searchResults, key = { it.ownerAccount }) { prof ->
                ProfileSummaryRowCard(prof, cardBg, cardBorder) { onOpenProfile(prof.handle) }
            }
        }
    }
}

@Composable
private fun ProfileSummaryRowCard(
    prof: FfiSocialProfileSummary,
    cardBg: Color,
    cardBorder: Color,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    SocialCard(cardBg, cardBorder, onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ProfileAvatarCircle(prof.displayName, prof.avatarUrl, 44.dp)
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = prof.displayName.ifBlank { prof.handle },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (prof.nowPlayingActive) {
                        StatusBadge("LIVE", Color(0xFF22C55E))
                    }
                }
                Text(
                    text = "@${prof.handle} · ${prof.followersCount} followers",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                if (!prof.nowPlayingTitle.isNullOrBlank()) {
                    Text(
                        text = "Listening: ${prof.nowPlayingTitle}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun FerricProfileDetailView(
    detail: FfiSocialProfileDetail,
    blend: FfiSocialBlendBundle?,
    cardBg: Color,
    cardBorder: Color,
    onBack: () -> Unit,
    onToggleFollow: () -> Unit,
    onLoadFollowList: (Boolean, String) -> Unit,
    onCreateBlend: () -> Unit,
    onClearBlend: () -> Unit,
    onSaveBlendPlaylist: (FfiSocialBlendBundle) -> Unit,
    onSaveSharedPlaylist: (String) -> Unit,
    onPlaySharedTracks: (List<FfiSocialSharedTrack>, Int, String, Long?) -> Unit,
    onDropSong: () -> Unit,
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
                    ProfileAvatarCircle(p.displayName, p.avatarUrl, 60.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = p.displayName.ifBlank { p.handle },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "@${p.handle}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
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
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (p.isFollowing) "Following" else "Follow")
                        }
                        Button(
                            onClick = onCreateBlend,
                            colors = ButtonDefaults.buttonColors(containerColor = BLEND_NEON_B),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Blend")
                        }
                        OutlinedButton(
                            onClick = onDropSong,
                            border = BorderStroke(1.dp, cardBorder),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Drop Song", modifier = Modifier.size(16.dp))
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
            items(detail.publishedPlaylists, key = { it.playlistId }) { pl ->
                SocialCard(cardBg, cardBorder) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (!pl.coverUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = pl.coverUrl,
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
                                text = "${pl.trackCount} songs · ${pl.savesCount} saves",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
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
                    Text("Play Blend", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onSave,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save Playlist", color = Color.White)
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
    cardBg: Color,
    cardBorder: Color,
    onBack: () -> Unit,
    onToggleFollow: () -> Unit,
    onSavePlaylist: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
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
                    ProfileAvatarCircle(profile.displayName, profile.avatarUrl, 58.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        StatusBadge("SPOTIFY PROFILE", SPOTIFY_GREEN)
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
                    }
                }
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
            }
        }
        items(profile.playlists, key = { it.id }) { pl ->
            SocialCard(cardBg, cardBorder) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SPOTIFY_GREEN.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!pl.coverUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = pl.coverUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = SPOTIFY_GREEN)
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
                            text = "${pl.trackCount} songs · by ${pl.ownerName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                    Button(
                        onClick = { onSavePlaylist(pl.id) },
                        colors = ButtonDefaults.buttonColors(containerColor = SPOTIFY_GREEN, contentColor = Color.Black),
                    ) {
                        Text("+ Save", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun JamRoomTab(
    jam: FfiSocialJamRoom?,
    currentTrack: FfiTrack?,
    cardBg: Color,
    cardBorder: Color,
    onCreateJam: (String, Boolean) -> Unit,
    onJoinJam: (String) -> Unit,
    onRefreshJam: () -> Unit,
    onSyncJamPush: (Boolean?) -> Unit,
    onAddCurrentToJamQueue: () -> Unit,
    onLeaveJam: () -> Unit,
    onCopyJamCode: (String) -> Unit,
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
                            colors = ButtonDefaults.buttonColors(containerColor = BLEND_NEON_B),
                        ) {
                            Text("Join")
                        }
                    }
                }
            }
        } else {
            item(key = "jam_active_card") {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, BLEND_NEON_C.copy(alpha = 0.55f)),
                    color = cardBg,
                    modifier = Modifier.fillMaxWidth(),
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
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = BLEND_NEON_C.copy(alpha = 0.16f),
                                modifier = Modifier.clickable { onCopyJamCode(jam.roomCode) },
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
                                        color = BLEND_NEON_C,
                                        letterSpacing = 2.sp,
                                    )
                                    Icon(
                                        Icons.Rounded.ContentCopy,
                                        contentDescription = "Copy Jam Code",
                                        tint = BLEND_NEON_C,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }

                        if (jam.title.isNotBlank()) {
                            val secs = (jam.positionMs / 1000uL).toLong()
                            val ts = "%02d:%02d".format(secs / 60L, secs % 60L)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = palette.accent.copy(alpha = 0.12f),
                                modifier = Modifier.fillMaxWidth(),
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
                                    colors = ButtonDefaults.buttonColors(containerColor = BLEND_NEON_B),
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
                                border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Leave Jam", color = Color(0xFFEF4444))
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
    cardBg: Color,
    cardBorder: Color,
    onUpdateProfile: (FfiSocialUpdateProfileRequest) -> Unit,
    onPublishPlaylist: (String) -> Unit,
    onLoadFollowList: (Boolean, String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val prof = social.myProfile?.profile
    var handle by remember(prof?.handle) { mutableStateOf(prof?.handle.orEmpty()) }
    var displayName by remember(prof?.displayName) { mutableStateOf(prof?.displayName.orEmpty()) }
    var bio by remember(prof?.bio) { mutableStateOf(prof?.bio.orEmpty()) }
    var spotifyUserId by remember(prof?.spotifyUserId) { mutableStateOf(prof?.spotifyUserId.orEmpty()) }
    var isPublic by remember(prof?.isPublic) { mutableStateOf(prof?.isPublic ?: true) }
    var shareActivity by remember(prof?.shareActivity) { mutableStateOf(prof?.shareActivity ?: true) }
    var privateSession by remember(prof?.privateSessionActive) {
        mutableStateOf(prof?.privateSessionActive ?: false)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "my_stats_bar") {
            if (prof != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SocialCard(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        modifier = Modifier.weight(1f),
                        onClick = { onLoadFollowList(true, "My Followers") },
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
                        onClick = { onLoadFollowList(false, "Following") },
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
                    subtitle = "Allow friends to search and follow your @handle",
                    checked = isPublic,
                    onCheckedChange = { isPublic = it },
                )
                PrivacyToggleRow(
                    title = "Share Listening Activity",
                    subtitle = "Show live playing track in followers' Friend Activity",
                    checked = shareActivity,
                    onCheckedChange = { shareActivity = it },
                )
                PrivacyToggleRow(
                    title = "Private Session (6 hours)",
                    subtitle = "Hide listening activity temporarily — auto-expires after 6h",
                    checked = privateSession,
                    onCheckedChange = { privateSession = it },
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        onUpdateProfile(
                            FfiSocialUpdateProfileRequest(
                                handle = handle.trim(),
                                displayName = displayName.trim(),
                                bio = bio.trim(),
                                avatarUrl = null,
                                spotifyUserId = spotifyUserId.trim(),
                                isPublic = isPublic,
                                shareActivity = shareActivity,
                                privateSession = privateSession,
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
            Text(
                text = "PUBLISH PLAYLISTS TO YOUR PROFILE",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = palette.accent,
                letterSpacing = 0.8.sp,
            )
        }

        val publishable = myPlaylists.filter { it.trackCount > 0u }
        if (publishable.isEmpty()) {
            item(key = "no_pub_pls") {
                Text(
                    text = "Create or sync a playlist first, then publish it here so friends can save it in 1 tap.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        } else {
            items(publishable.take(15), key = { it.id }) { pl ->
                SocialCard(cardBg, cardBorder) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pl.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${pl.trackCount} songs",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                            )
                        }
                        OutlinedButton(
                            onClick = { onPublishPlaylist(pl.id) },
                            border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.7f)),
                        ) {
                            Text("Publish", color = palette.accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ProfileAvatarCircle(
    displayName: String,
    avatarUrl: String?,
    sizeDp: androidx.compose.ui.unit.Dp,
) {
    val palette = LocalFerricPalette.current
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
        if (!avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = avatarUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "F"
            Text(
                text = initial,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Black,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun StatusBadge(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.48f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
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
    val clickMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = cardBg,
        border = BorderStroke(1.dp, cardBorder),
        modifier = modifier
            .fillMaxWidth()
            .then(clickMod),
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
    cursorColor = accentColor,
)
