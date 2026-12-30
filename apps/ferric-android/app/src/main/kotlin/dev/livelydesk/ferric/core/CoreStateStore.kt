package dev.livelydesk.ferric.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.toArgb
import coil3.SingletonImageLoader
import dev.livelydesk.ferric.BuildConfig
import dev.livelydesk.ferric.auth.SilentSpotifyRefresher
import dev.livelydesk.ferric.auth.WebCookieCleaner
import dev.livelydesk.ferric.connect.ConnectNsdHelper
import dev.livelydesk.ferric.local.LocalMediaScanner
import dev.livelydesk.ferric.playback.OutputRouteHelper
import dev.livelydesk.ferric.playback.PlaybackFocusCoordinator
import dev.livelydesk.ferric.ui.theme.CoverShadeColors
import dev.livelydesk.ferric.ui.theme.CoverShadeExtractor
import dev.livelydesk.ferric.widget.FerricWidgetUpdater
import java.io.File
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.ferric_mobile_ffi.FerricMobileCore
import uniffi.ferric_mobile_ffi.FfiAccountStatus
import uniffi.ferric_mobile_ffi.FfiAlbumSummary
import uniffi.ferric_mobile_ffi.FfiAnnualRecap
import uniffi.ferric_mobile_ffi.FfiArtistSummary
import uniffi.ferric_mobile_ffi.FfiAutoEqProfile
import uniffi.ferric_mobile_ffi.FfiCardKind
import uniffi.ferric_mobile_ffi.FfiCollectionDetail
import uniffi.ferric_mobile_ffi.FfiConnectState
import uniffi.ferric_mobile_ffi.FfiDetailSort
import uniffi.ferric_mobile_ffi.FfiDeviceKind
import uniffi.ferric_mobile_ffi.FfiDspSettings
import uniffi.ferric_mobile_ffi.FfiEqConfig
import uniffi.ferric_mobile_ffi.FfiEventSink
import uniffi.ferric_mobile_ffi.FfiHomeState
import uniffi.ferric_mobile_ffi.FfiListeningStats
import uniffi.ferric_mobile_ffi.FfiLyricsState
import uniffi.ferric_mobile_ffi.FfiPlaylist
import uniffi.ferric_mobile_ffi.FfiPlaylistSort
import uniffi.ferric_mobile_ffi.FfiPlaylistSourceFilter
import uniffi.ferric_mobile_ffi.FfiQrCode
import uniffi.ferric_mobile_ffi.FfiRepeatMode
import uniffi.ferric_mobile_ffi.FfiSearchResults
import uniffi.ferric_mobile_ffi.FfiSocialBlendBundle
import uniffi.ferric_mobile_ffi.FfiSocialDmThreadSummary
import uniffi.ferric_mobile_ffi.FfiSocialFeedItem
import uniffi.ferric_mobile_ffi.FfiSocialGroupSummary
import uniffi.ferric_mobile_ffi.FfiSocialInboxBundle
import uniffi.ferric_mobile_ffi.FfiSocialJamRoom
import uniffi.ferric_mobile_ffi.FfiSocialMeBundle
import uniffi.ferric_mobile_ffi.FfiSocialMessageItem
import uniffi.ferric_mobile_ffi.FfiSocialProfileDetail
import uniffi.ferric_mobile_ffi.FfiSocialProfileSummary
import uniffi.ferric_mobile_ffi.FfiSocialReactionCount
import uniffi.ferric_mobile_ffi.FfiSocialSendMessageRequest
import uniffi.ferric_mobile_ffi.FfiSocialSharedTrack
import uniffi.ferric_mobile_ffi.FfiSocialThreadBundle
import uniffi.ferric_mobile_ffi.FfiSocialUpdateProfileRequest
import uniffi.ferric_mobile_ffi.FfiSpotifyFollowUser
import uniffi.ferric_mobile_ffi.FfiSpotifyPublicProfile
import uniffi.ferric_mobile_ffi.FfiStorageStats
import uniffi.ferric_mobile_ffi.FfiTelemetry
import uniffi.ferric_mobile_ffi.FfiThemeConfig
import uniffi.ferric_mobile_ffi.FfiTrack
import uniffi.ferric_mobile_ffi.FfiTrackSource
import uniffi.ferric_mobile_ffi.FfiVideoStreamsState

internal fun humanizeUiError(raw: String?, context: String? = null): String {
    var cleaned = raw.orEmpty()
        .trim()
        .lineSequence()
        .firstOrNull()
        ?.trim()
        .orEmpty()
    val prefixes = listOf(
        "reason=",
        "controller state error:",
        "provider error:",
        "network request failed:",
        "io error:",
        "database error:",
        "operationfailed:",
        "ferricerror:",
    )
    var stripped = true
    while (stripped && cleaned.isNotEmpty()) {
        stripped = false
        for (prefix in prefixes) {
            if (cleaned.startsWith(prefix, ignoreCase = true)) {
                cleaned = cleaned.substring(prefix.length).trim()
                stripped = true
            }
        }
    }
    val firstLine = cleaned
    if (firstLine.isEmpty()) {
        return if (!context.isNullOrBlank()) {
            "Couldn't $context. Please try again."
        } else {
            "Something went wrong. Please try again."
        }
    }
    val lower = firstLine.lowercase()
    return when {
        listOf(
            "you're offline",
            "no internet",
            "network is unreachable",
            "network unreachable",
            "no route to host",
            "failed to lookup",
            "no such host",
            "os error 11001",
            "os error 101",
            "os error 111",
            "connection refused",
            "unknownhostexception",
            "dns",
        ).any { lower.contains(it) } -> if (!context.isNullOrBlank()) {
            "You're offline. Couldn't $context — check your internet connection."
        } else {
            "You're offline. Please check your internet connection and try again."
        }
        listOf("timed out", "timeout", "deadline", "os error 110", "os error 10060").any { lower.contains(it) } ->
            if (!context.isNullOrBlank()) {
                "Connection timed out while trying to $context. Try again."
            } else {
                "Connection timed out. Please check your internet and try again."
            }
        listOf("connection reset", "broken pipe", "unexpected eof", "tls", "ssl").any { lower.contains(it) } ->
            "Connection was interrupted. Please try again."
        lower.contains("429") || lower.contains("rate limit") ->
            "Too many requests right now. Wait a moment and try again."
        listOf("http 500", "http 502", "http 503", "http 504").any { lower.contains(it) } ->
            "Music service is temporarily unavailable. Please try again shortly."
        else -> firstLine.take(140)
    }
}

/**
 * High-frequency (5 Hz) playback progress stream separated from [PlaybackUiState] so only
 * seekbars, timestamps, lyrics highlighter, and spectrum meters recompose during playback.
 */
private val EMPTY_SPECTRUM: List<Int> = emptyList()

@Immutable
data class PlaybackProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val spectrumBins: List<Int> = EMPTY_SPECTRUM,
)

@Immutable
data class SocialUiState(
    val isLoading: Boolean = false,
    val myProfile: FfiSocialMeBundle? = null,
    val feed: List<FfiSocialFeedItem> = emptyList(),
    val inbox: FfiSocialInboxBundle? = null,
    val friends: List<FfiSocialProfileSummary> = emptyList(),
    val myFollowers: List<FfiSocialProfileSummary> = emptyList(),
    val myFollowing: List<FfiSocialProfileSummary> = emptyList(),
    val activePeerHandle: String? = null,
    val activeGroupId: String? = null,
    val activeThread: FfiSocialThreadBundle? = null,
    val searchResults: List<FfiSocialProfileSummary> = emptyList(),
    val searchQuery: String = "",
    val searchLabel: String = "People on Ferric",
    val spotifySearchResults: List<FfiSpotifyFollowUser> = emptyList(),
    val spotifySearchActive: Boolean = false,
    val spotifySearchNote: String? = null,
    val selectedProfile: FfiSocialProfileDetail? = null,
    val spotifyProfile: FfiSpotifyPublicProfile? = null,
    val activeBlend: FfiSocialBlendBundle? = null,
    val activeJam: FfiSocialJamRoom? = null,
    val followListTitle: String? = null,
    val followListKind: String? = null,
    val followListTargetHandle: String? = null,
    val followListProfiles: List<FfiSocialProfileSummary> = emptyList(),
    val followListFromDiscover: Boolean = false,
    val spotifyFollowList: List<FfiSpotifyFollowUser> = emptyList(),
    val spotifyFollowListNote: String? = null,
    val authError: String? = null,
)

@Immutable
data class UpdateCheckOutcome(
    val hasUpdate: Boolean = false,
    val upToDate: Boolean = false,
    val tag: String? = null,
    val releaseUrl: String? = null,
    val summary: String? = null,
    val error: String? = null,
)

@Immutable
data class PlaybackUiState(
    val tracks: List<FfiTrack> = emptyList(),
    val likedTracks: List<FfiTrack> = emptyList(),
    val recentTracks: List<FfiTrack> = emptyList(),
    val localTracks: List<FfiTrack> = emptyList(),
    val offlineTracks: List<FfiTrack> = emptyList(),
    val offlineTrackIds: Set<String> = emptySet(),
    val downloadProgress: Map<String, Int> = emptyMap(),
    val storageStats: FfiStorageStats? = null,
    val listeningStats: FfiListeningStats? = null,
    val annualRecap: FfiAnnualRecap? = null,
    val playlists: List<FfiPlaylist> = emptyList(),
    val allPlaylists: List<FfiPlaylist> = emptyList(),
    val libraryRevision: Long = 0L,
    val lastMigratedPlaylist: Pair<String, String>? = null,
    val detailLoadFailureCount: Long = 0L,
    val albums: List<FfiAlbumSummary> = emptyList(),
    val artists: List<FfiArtistSummary> = emptyList(),
    val playlistSourceFilter: FfiPlaylistSourceFilter = FfiPlaylistSourceFilter.ALL,
    val playlistSort: FfiPlaylistSort = FfiPlaylistSort.NEWEST,
    val homeState: FfiHomeState = FfiHomeState(
        chips = emptyList(),
        selectedMoodIdx = null,
        quickPicks = emptyList(),
        stations = emptyList(),
        shelves = emptyList(),
        isLoading = false,
        isLoadingMore = false,
    ),
    val searchResults: FfiSearchResults = FfiSearchResults(
        query = "",
        localTracks = emptyList(),
        onlineTracks = emptyList(),
        onlineCards = emptyList(),
        isLoading = false,
    ),
    val recentSearches: List<String> = emptyList(),
    val activeDetail: FfiCollectionDetail? = null,
    val originalDetailTracks: List<FfiTrack> = emptyList(),
    val detailSort: FfiDetailSort = FfiDetailSort.ORIGINAL,
    val accountStatus: FfiAccountStatus = FfiAccountStatus(
        spotifyConnected = false,
        spotifyUserName = "",
        spotifyUserId = "",
        spotifyPlaylistCount = 0u,
        spotifyLikedCount = 0u,
        spotifyWebExpiresAtMs = 0L,
        youtubeConnected = false,
        youtubeChannelName = "",
        youtubeAccountId = "",
        youtubePlaylistCount = 0u,
        subsonicConnected = false,
        subsonicUrl = "",
        subsonicUsername = "",
    ),
    val themeConfig: FfiThemeConfig? = null,
    val coverShade: CoverShadeColors = CoverShadeColors(),
    val customBgImagePath: String? = null,
    val customBgDim: Float = 0.42f,
    val customBgBlur: Float = 0.0f,
    val customBgScale: Float = 1.0f,
    val customBgOffsetX: Float = 0.0f,
    val customBgOffsetY: Float = 0.0f,
    val eqConfig: FfiEqConfig? = null,
    val eqPresets: List<String> = emptyList(),
    val autoEqProfiles: List<FfiAutoEqProfile> = emptyList(),
    val dspSettings: FfiDspSettings? = null,
    val lyricsState: FfiLyricsState = FfiLyricsState(
        trackId = "",
        lines = emptyList(),
        sourceName = "",
        isSynced = false,
        offsetMs = 0L,
        isLoading = false,
    ),
    val videoStreams: FfiVideoStreamsState = FfiVideoStreamsState(
        trackId = "",
        videoId = "",
        isOfficialMv = false,
        options = emptyList(),
        isLoading = false,
    ),
    val currentTrack: FfiTrack? = null,
    val queueHistory: List<FfiTrack> = emptyList(),
    val streakCelebrationDays: Int = 0,
    val streakCelebrationPrevDays: Int = 0,
    val streakCelebrationIsPreview: Boolean = false,
    val upNext: List<FfiTrack> = emptyList(),
    val isExtendingQueue: Boolean = false,
    val queueExtendExhausted: Boolean = false,
    val miniPlayerDismissed: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val sampleRate: Int = 0,
    val outputRate: Int = 0,
    val isCrossfading: Boolean = false,
    val spectrumBins: List<Int> = List(8) { 0 },
    val seekSyncNonce: Long = 0L,
    val sleepTimerRemainingSecs: Long = 0L,
    val shuffle: Boolean = false,
    val repeatMode: FfiRepeatMode = FfiRepeatMode.OFF,
    val localVolume: Float = 1.0f,
    val activeOutputRoute: String = "Phone Speaker",
    val connectState: FfiConnectState = FfiConnectState(
        enabled = true,
        localDeviceId = "",
        localDeviceName = "This phone",
        localDeviceKind = FfiDeviceKind.PHONE,
        localIp = "127.0.0.1",
        localTcpPort = 0u,
        roomTagsHex = ",",
        activeSpeakerId = "",
        isLocalActiveSpeaker = true,
        isAccountReady = false,
        relayConnected = false,
        peers = emptyList(),
        pendingApprovals = emptyList(),
        trustedDevices = emptyList(),
        activeRemoteQueue = emptyList(),
        activeRemoteQueueIndex = 0u,
    ),
    val connectQrCode: FfiQrCode? = null,
    val autoCheckUpdates: Boolean = true,
    val availableUpdate: UpdateCheckOutcome? = null,
    val startupUpdatePopup: UpdateCheckOutcome? = null,
    val updateInstallState: ApkInstallStatus = ApkInstallStatus.Idle,
    val statusMessage: String? = null,
    val isReady: Boolean = false,
    val isStartingLocalPlayback: Boolean = false,
)

fun PlaybackUiState.activeDisplayTrack(): FfiTrack? {
    if (connectState.isLocalActiveSpeaker) return currentTrack
    val peer = connectState.peers.firstOrNull {
        it.connected && it.deviceId == connectState.activeSpeakerId
    } ?: return currentTrack
    val qIdx = connectState.activeRemoteQueueIndex.toInt()
    val fromIdx = connectState.activeRemoteQueue.getOrNull(qIdx)
    val queueMatch = when {
        fromIdx != null && (peer.activeTrackId == null || fromIdx.id == peer.activeTrackId) -> fromIdx
        !peer.activeTrackId.isNullOrBlank() -> connectState.activeRemoteQueue.firstOrNull { it.id == peer.activeTrackId }
        else -> null
    }
    if (queueMatch != null) {
        val isLiked = queueMatch.liked || likedTracks.any { it.id == queueMatch.id }
        return if (isLiked != queueMatch.liked) queueMatch.copy(liked = isLiked) else queueMatch
    }
    if (peer.nowPlayingTitle.isBlank() && peer.activeTrackId.isNullOrBlank()) return currentTrack
    val tid = peer.activeTrackId?.takeIf { it.isNotBlank() } ?: "remote:${peer.deviceId}"
    val ytVid = tid.removePrefix("yt:video:").takeIf { tid.startsWith("yt:video:") && it.isNotBlank() }
    val spId = tid.removePrefix("sp:track:").takeIf { tid.startsWith("sp:track:") && it.isNotBlank() }
    val remoteLiked = likedTracks.any { it.id == tid }
    return FfiTrack(
        id = tid,
        title = peer.nowPlayingTitle,
        artist = peer.nowPlayingArtist,
        album = "",
        durationMs = peer.durationMs,
        path = null,
        source = if (ytVid != null) FfiTrackSource.YOU_TUBE_MUSIC else FfiTrackSource.SPOTIFY,
        codec = if (peer.viaRelay) "CLOUD" else "WIFI",
        sampleRate = 48_000u,
        bitDepth = 16u,
        bitrateKbps = 128u,
        spotifyId = spId,
        youtubeVideoId = ytVid,
        thumbnailUrl = peer.nowPlayingThumbnailUrl,
        replayGainDb = 0,
        liked = remoteLiked,
    )
}

fun PlaybackUiState.activeDisplayIsPlaying(): Boolean {
    if (connectState.isLocalActiveSpeaker) return isPlaying
    val peer = connectState.peers.firstOrNull {
        it.connected && it.deviceId == connectState.activeSpeakerId
    } ?: return isPlaying
    return peer.isPlaying
}

fun PlaybackUiState.hasConnectedRemotePeer(): Boolean =
    connectState.enabled && connectState.peers.any { it.connected }

fun PlaybackUiState.hasActiveRemoteSpeaker(): Boolean =
    connectState.enabled &&
        !connectState.isLocalActiveSpeaker &&
        connectState.peers.any { it.connected && it.deviceId == connectState.activeSpeakerId }

fun PlaybackUiState.shouldPreserveSessionOnBack(): Boolean =
    ((isPlaying || isStartingLocalPlayback) && connectState.isLocalActiveSpeaker) ||
        hasActiveRemoteSpeaker() ||
        hasConnectedRemotePeer()

fun PlaybackUiState.asStoppedDisplayState(): PlaybackUiState =
    copy(
        isPlaying = false,
        isCrossfading = false,
        isStartingLocalPlayback = false,
        connectState = connectState.copy(
            peers = connectState.peers.map { it.copy(isPlaying = false) },
        ),
    )

internal fun shouldResumeLocalTrackOnPlay(
    isLocalActiveSpeaker: Boolean,
    currentTrackId: String?,
): Boolean = isLocalActiveSpeaker && currentTrackId == null

internal fun resolveResumeCandidateIds(
    currentTrackId: String?,
    cachedWidgetTrackId: String?,
    recentFirstId: String?,
    libraryFirstId: String?,
): List<String> = listOfNotNull(
    currentTrackId?.takeIf { it.isNotBlank() },
    cachedWidgetTrackId?.takeIf { it.isNotBlank() },
    recentFirstId?.takeIf { it.isNotBlank() },
    libraryFirstId?.takeIf { it.isNotBlank() },
).distinct()

internal fun reconstructFfiTrackFromWidgetCache(
    cached: dev.livelydesk.ferric.widget.CachedWidgetTrack,
): FfiTrack? {
    val id = cached.trackId.trim()
    if (id.isEmpty() || cached.title.isBlank()) return null
    val source: FfiTrackSource
    val ytVid: String?
    val spotifyId: String?
    val codec: String
    when {
        id.startsWith("yt:video:") -> {
            val vid = id.removePrefix("yt:video:").trim()
            if (vid.isEmpty()) return null
            source = FfiTrackSource.YOU_TUBE_MUSIC
            ytVid = vid
            spotifyId = null
            codec = "OPUS"
        }
        id.startsWith("spotify:track:") || id.startsWith("sp:") -> {
            source = FfiTrackSource.SPOTIFY
            ytVid = null
            spotifyId = id
            codec = "AAC"
        }
        id.startsWith("subsonic:") -> {
            source = FfiTrackSource.SUBSONIC
            ytVid = null
            spotifyId = null
            codec = "STREAM"
        }
        else -> return null
    }
    return FfiTrack(
        id = id,
        title = cached.title,
        artist = cached.artist,
        album = cached.album,
        durationMs = cached.durationMs.coerceAtLeast(0L).toULong(),
        path = null,
        source = source,
        codec = codec,
        sampleRate = 48_000u,
        bitDepth = 16u,
        bitrateKbps = 160u,
        spotifyId = spotifyId,
        youtubeVideoId = ytVid,
        thumbnailUrl = cached.thumbnailUrl,
        replayGainDb = 0,
        liked = cached.liked,
    )
}

internal fun applyDownloadProgressUpdate(
    prev: Map<String, Int>,
    trackId: String,
    percent: UByte,
): Map<String, Int> {
    val pct = percent.toInt()
    if (pct >= 100) {
        if (!prev.containsKey(trackId)) return prev
        return prev.toMutableMap().apply { remove(trackId) }
    }
    val clamped = pct.coerceIn(0, 99)
    if (prev[trackId] == clamped) return prev
    return prev.toMutableMap().apply { put(trackId, clamped) }
}

internal fun shouldTriggerAutoQueueExtend(
    isRemote: Boolean,
    nearEnd: Boolean,
    isExtending: Boolean,
    isExhausted: Boolean,
    hasCurrentTrack: Boolean,
    currentAnchor: Pair<String?, Int>,
    lastAttemptAnchor: Pair<String?, Int>?,
): Boolean =
    !isRemote &&
        nearEnd &&
        !isExtending &&
        !isExhausted &&
        hasCurrentTrack &&
        currentAnchor != lastAttemptAnchor

internal fun shouldHandleSearchBackToBrowse(
    isSearchTab: Boolean,
    hasDetail: Boolean,
    showFullPlayer: Boolean,
    showShareCard: Boolean,
    hasActiveSheets: Boolean,
    showLaunchSplash: Boolean,
    hasUpdatePopup: Boolean,
    query: String,
    activeGenre: String?,
    resultQuery: String,
): Boolean =
    isSearchTab &&
        !hasDetail &&
        !showFullPlayer &&
        !showShareCard &&
        !hasActiveSheets &&
        !showLaunchSplash &&
        !hasUpdatePopup &&
        (query.isNotEmpty() || activeGenre != null || resultQuery.isNotEmpty())

/**
 * Pure state reducer kept JVM-testable without native `.so` loading.
 */
object PlaybackStateReducer {
    fun applyProgress(prev: PlaybackProgress, t: FfiTelemetry): PlaybackProgress {
        val reportedDur = t.durationMs.toLong().coerceAtLeast(0L)
        val safeDur = if (reportedDur > 0L) reportedDur else prev.durationMs.coerceAtLeast(0L)
        val rawPos = t.positionMs.toLong().coerceAtLeast(0L)
        val safePos = if (safeDur > 0L) rawPos.coerceIn(0L, safeDur) else rawPos
        val nextBins = if (t.spectrumBins.size == 8) {
            val same = prev.spectrumBins.size == 8 &&
                (0 until 8).all { i ->
                    prev.spectrumBins[i] == t.spectrumBins[i].toInt().coerceIn(0, 1000)
                }
            if (same) prev.spectrumBins else t.spectrumBins.map { it.toInt().coerceIn(0, 1000) }
        } else {
            prev.spectrumBins
        }
        if (prev.positionMs == safePos && prev.durationMs == safeDur && nextBins === prev.spectrumBins) {
            return prev
        }
        return PlaybackProgress(
            positionMs = safePos,
            durationMs = safeDur,
            spectrumBins = nextBins,
        )
    }

    fun applyLowFreqTelemetry(state: PlaybackUiState, t: FfiTelemetry): PlaybackUiState {
        val nextDur = t.durationMs.toLong().coerceAtLeast(0L)
        val nextSr = t.sampleRate.toInt()
        val nextOr = t.outputRate.toInt()
        if (state.isPlaying == t.isPlaying &&
            state.durationMs == nextDur &&
            state.sampleRate == nextSr &&
            state.outputRate == nextOr &&
            state.isCrossfading == t.isCrossfading
        ) {
            return state
        }
        return state.copy(
            isPlaying = t.isPlaying,
            durationMs = nextDur,
            sampleRate = nextSr,
            outputRate = nextOr,
            isCrossfading = t.isCrossfading,
        )
    }

    fun applyTelemetry(state: PlaybackUiState, t: FfiTelemetry): PlaybackUiState = state.copy(
        isPlaying = t.isPlaying,
        positionMs = t.positionMs.toLong().coerceAtLeast(0L),
        durationMs = t.durationMs.toLong().coerceAtLeast(0L),
        sampleRate = t.sampleRate.toInt(),
        outputRate = t.outputRate.toInt(),
        isCrossfading = t.isCrossfading,
        spectrumBins = if (t.spectrumBins.size == 8) {
            t.spectrumBins.map { it.toInt().coerceIn(0, 1000) }
        } else {
            state.spectrumBins
        },
    )

    fun applyNowPlaying(state: PlaybackUiState, track: FfiTrack?): PlaybackUiState = state.copy(
        currentTrack = track,
        durationMs = track?.durationMs?.toLong()?.coerceAtLeast(0L) ?: state.durationMs,
    )
}

object UpdatePopupPolicy {
    fun resolveStartupPopup(
        outcome: UpdateCheckOutcome?,
        autoCheckEnabled: Boolean,
        skippedTag: String?,
    ): UpdateCheckOutcome? {
        if (!autoCheckEnabled || outcome == null) return null
        if (!outcome.hasUpdate || outcome.error != null) return null
        val tag = outcome.tag?.trim().orEmpty()
        if (tag.isEmpty() || tag == skippedTag?.trim()) return null
        return outcome
    }
}

/**
 * Singleton runtime bridge owning the Rust [FerricMobileCore] handle and exposing Compose-friendly
 * [StateFlow] snapshots. All FFI mutations execute off the Main Thread via [Dispatchers.IO].
 */
class CoreStateStore(private val appContext: Context) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> },
    )
    // Strict FIFO single-thread lane for AudioFocus/ducking/play/pause commands so rapid focus
    // transitions (e.g. CAN_DUCK -> GAIN) never reorder across Dispatchers.IO threads.
    private val playbackControlDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val coreLock = Any()

    @Volatile
    private var core: FerricMobileCore? = null

    private val appForeground = AtomicBoolean(true)
    private val startupUpdateChecked = AtomicBoolean(false)
    private val bootstrapped = AtomicBoolean(false)
    private val lifecycleGen = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var lastExtractedArtUrl: String? = null

    private val localSearchJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private val onlineSearchJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private val autoEqSearchJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private val sleepTimerPollJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private val remoteProgressJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private val updateDownloadJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private val localPlaybackStartTimeoutJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)

    private fun replaceJob(slot: java.util.concurrent.atomic.AtomicReference<Job?>, next: Job?) {
        slot.getAndSet(next)?.cancel()
    }

    private fun armLocalPlaybackStartTimeout() {
        val job = scope.launch {
            delay(10_000L)
            _uiState.update { prev ->
                if (prev.isStartingLocalPlayback && !prev.isPlaying) {
                    prev.copy(isStartingLocalPlayback = false)
                } else {
                    prev
                }
            }
        }
        replaceJob(localPlaybackStartTimeoutJob, job)
    }

    private fun clearLocalPlaybackStartTimeout() {
        replaceJob(localPlaybackStartTimeoutJob, null)
    }

    @Volatile
    private var remoteTickerKey: String = ""

    @Volatile
    private var remoteAnchorPosMs: Long = 0L

    @Volatile
    private var remoteAnchorMonoMs: Long = 0L

    @Volatile
    private var remoteDurationMs: Long = 0L

    @Volatile
    private var pendingRemoteSeekHoldUntilMonoMs: Long = 0L

    @Volatile
    private var pendingRemoteSeekTargetMs: Long = 0L

    @Volatile
    private var lastWidgetProgressPushMonoMs: Long = 0L

    @Volatile
    private var extendAttemptTrackId: String? = null

    @Volatile
    private var extendAttemptUpNextSize: Int = -1

    private val pendingExportTextRef = java.util.concurrent.atomic.AtomicReference<String?>(null)

    fun setPendingExportText(text: String?) {
        pendingExportTextRef.set(text)
    }

    fun consumePendingExportText(): String? = pendingExportTextRef.getAndSet(null)

    private val _uiState = MutableStateFlow(
        PlaybackUiState(
            activeOutputRoute = OutputRouteHelper.activeOutputLabel(appContext),
        ),
    )
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    private val _playbackProgress = MutableStateFlow(PlaybackProgress())
    val playbackProgress: StateFlow<PlaybackProgress> = _playbackProgress.asStateFlow()

    private val _socialState = MutableStateFlow(SocialUiState())
    val socialState: StateFlow<SocialUiState> = _socialState.asStateFlow()

    private val _trimMemoryTick = MutableStateFlow(0)
    val trimMemoryTick: StateFlow<Int> = _trimMemoryTick.asStateFlow()

    init {
        PlaybackFocusCoordinator.ensureInitialized(appContext, this)
    }

    @Volatile
    private var cachedSpotifySpDc: String? = null
    private val spotifyLoginGen = AtomicLong(0L)
    private val manualSpotifyLoginGen = AtomicLong(0L)
    private val spotifyLoginMutex = kotlinx.coroutines.sync.Mutex()

    private val presenceHeartbeatJob = AtomicReference<Job?>(null)
    private val connectVolumeJob = AtomicReference<Job?>(null)
    private val connectVolumeRunning = AtomicBoolean(false)
    @Volatile
    private var pendingConnectVol: Pair<String, Float>? = null
    private val inFlightPlaylistSaves = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val silentSpotifyRefresher = SilentSpotifyRefresher(
        appContext = appContext,
        onRefreshed = { token, cookie, expiresAtMs ->
            completeSpotifyLogin(
                accessToken = token,
                cookie = cookie,
                triggerSync = true,
                fromSilentRefresh = true,
                expiresAtMs = expiresAtMs,
            )
        },
        onFailed = {
            _uiState.update {
                it.copy(statusMessage = "Spotify session expired. Open You > Accounts to sign in again.")
            }
        },
        fallbackSpDcProvider = {
            if (!_uiState.value.accountStatus.spotifyConnected) {
                null
            } else {
                cachedSpotifySpDc ?: runCatching { core?.getSpotifyWebCookieForRefresh() }.getOrNull()
            }
        },
    )

    private val nsdHelper = ConnectNsdHelper(appContext) { devId, devName, kind, ip, port, tags ->
        scope.launch {
            core?.notifyMdnsPeer(
                deviceId = devId,
                deviceName = devName,
                deviceKind = kind,
                ip = ip,
                tcpPort = port.toUShort(),
                roomTagsHex = tags,
            )
        }
    }

    private val connectivityManager: ConnectivityManager? =
        runCatching { appContext.getSystemService(ConnectivityManager::class.java) }.getOrNull()

    private val netCallbackFirstPass = AtomicBoolean(true)

    @Volatile
    private var registeredNetworkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        loadCustomBackgroundPrefs()
        registerConnectNetworkCallback()
    }

    private fun loadCustomBackgroundPrefs() {
        val prefs = appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
        val rawPath = prefs.getString("custom_bg_path", null)?.takeIf { it.isNotBlank() && File(it).isFile }
        val dim = prefs.getFloat("custom_bg_dim", 0.42f).coerceIn(0f, 0.85f)
        val blur = prefs.getFloat("custom_bg_blur", 0.0f).coerceIn(0f, 1.0f)
        val scale = prefs.getFloat("custom_bg_scale", 1.0f).coerceIn(0.5f, 3.0f)
        val offsetX = prefs.getFloat("custom_bg_offset_x", 0.0f).coerceIn(-1.0f, 1.0f)
        val offsetY = prefs.getFloat("custom_bg_offset_y", 0.0f).coerceIn(-1.0f, 1.0f)
        _uiState.update {
            it.copy(
                customBgImagePath = rawPath,
                customBgDim = dim,
                customBgBlur = blur,
                customBgScale = scale,
                customBgOffsetX = offsetX,
                customBgOffsetY = offsetY,
            )
        }
    }

    fun setCustomBackgroundPhoto(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            runCatchingCancelSafe {
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val src = android.graphics.ImageDecoder.createSource(appContext.contentResolver, uri)
                    android.graphics.ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width.coerceAtLeast(1)
                        val h = info.size.height.coerceAtLeast(1)
                        val maxSide = maxOf(w, h)
                        if (maxSide > 1920) {
                            val ratio = 1920f / maxSide.toFloat()
                            decoder.setTargetSize(
                                (w * ratio).toInt().coerceAtLeast(1),
                                (h * ratio).toInt().coerceAtLeast(1),
                            )
                        }
                    }
                } else {
                    appContext.contentResolver.openInputStream(uri)?.use { stream ->
                        android.graphics.BitmapFactory.decodeStream(stream)
                    } ?: error("Cannot open selected image")
                }
                val outFile = File(appContext.filesDir, "custom_bg_${System.currentTimeMillis()}.jpg")
                outFile.outputStream().use { out ->
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out)
                }
                val photoShade = if (_uiState.value.currentTrack == null) {
                    runCatching { CoverShadeExtractor.extractFromBitmap(bmp) }.getOrNull()
                } else {
                    null
                }
                bmp.recycle()
                val prevPath = _uiState.value.customBgImagePath
                if (!prevPath.isNullOrBlank() && prevPath != outFile.absolutePath) {
                    runCatching {
                        val oldFile = File(prevPath)
                        if (oldFile.parentFile == appContext.filesDir && oldFile.name.startsWith("custom_bg_")) {
                            oldFile.delete()
                        }
                    }
                }
                appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
                    .edit()
                    .putString("custom_bg_path", outFile.absolutePath)
                    .putFloat("custom_bg_scale", 1.0f)
                    .putFloat("custom_bg_offset_x", 0.0f)
                    .putFloat("custom_bg_offset_y", 0.0f)
                    .apply()
                _uiState.update {
                    it.copy(
                        customBgImagePath = outFile.absolutePath,
                        customBgScale = 1.0f,
                        customBgOffsetX = 0.0f,
                        customBgOffsetY = 0.0f,
                        coverShade = photoShade ?: it.coverShade,
                    )
                }
                postToast("Custom background photo applied")
            }.onFailure { err ->
                postToast("Could not load photo: ${humanizeUiError(err.message)}")
            }
        }
    }

    fun clearCustomBackgroundPhoto() {
        scope.launch(Dispatchers.IO) {
            val prevPath = _uiState.value.customBgImagePath
            if (!prevPath.isNullOrBlank()) {
                runCatching {
                    val oldFile = File(prevPath)
                    if (oldFile.parentFile == appContext.filesDir && oldFile.name.startsWith("custom_bg_")) {
                        oldFile.delete()
                    }
                }
            }
            appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
                .edit()
                .remove("custom_bg_path")
                .apply()
            _uiState.update { it.copy(customBgImagePath = null) }
            postToast("Custom background removed")
        }
    }

    fun setCustomBackgroundStyle(
        dim: Float,
        blur: Float,
        scale: Float = _uiState.value.customBgScale,
        offsetX: Float = _uiState.value.customBgOffsetX,
        offsetY: Float = _uiState.value.customBgOffsetY,
        persist: Boolean = true,
    ) {
        val cDim = dim.coerceIn(0f, 0.85f)
        val cBlur = blur.coerceIn(0f, 1.0f)
        val cScale = scale.coerceIn(0.5f, 3.0f)
        val cOffX = offsetX.coerceIn(-1.0f, 1.0f)
        val cOffY = offsetY.coerceIn(-1.0f, 1.0f)
        _uiState.update {
            it.copy(
                customBgDim = cDim,
                customBgBlur = cBlur,
                customBgScale = cScale,
                customBgOffsetX = cOffX,
                customBgOffsetY = cOffY,
            )
        }
        if (persist) {
            appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
                .edit()
                .putFloat("custom_bg_dim", cDim)
                .putFloat("custom_bg_blur", cBlur)
                .putFloat("custom_bg_scale", cScale)
                .putFloat("custom_bg_offset_x", cOffX)
                .putFloat("custom_bg_offset_y", cOffY)
                .apply()
        }
    }

    private fun registerConnectNetworkCallback() {
        val cm = connectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (netCallbackFirstPass.compareAndSet(true, false)) return
                if (appForeground.get()) {
                    if (_uiState.value.connectState.enabled) {
                        scope.launch { core?.setConnectForeground(true) }
                        nsdHelper.restartDiscoveryOnNetworkChange()
                    }
                    scope.launch(Dispatchers.IO) {
                        core?.let { sendCurrentPresenceNow(it) }
                    }
                }
            }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) {
            registeredNetworkCallback = cb
        }
    }

    private fun stableDeviceId(): String {
        val prefs = appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
        val existing = prefs.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val generated = "android_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        prefs.edit().putString("device_id", generated).apply()
        return generated
    }

    private fun friendlyDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val brand = Build.MANUFACTURER?.trim().orEmpty()
        return when {
            model.isBlank() -> "Ferric Android"
            brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) -> "$brand $model"
            else -> model
        }.take(48)
    }

    private val eventSink = object : FfiEventSink {
        override fun onPlaybackTelemetry(telemetry: FfiTelemetry) {
            val prevPlaying = _uiState.value.isPlaying
            // High-frequency progress goes exclusively to playbackProgress (zero root recomposition).
            val nextProg = PlaybackStateReducer.applyProgress(_playbackProgress.value, telemetry)
            _playbackProgress.value = nextProg
            // Low-frequency state only triggers _uiState emission when discrete values actually change.
            var clearedStarting = false
            _uiState.update { prev ->
                val updated = PlaybackStateReducer.applyLowFreqTelemetry(prev, telemetry)
                if (telemetry.isPlaying && updated.isStartingLocalPlayback) {
                    clearedStarting = true
                    updated.copy(isStartingLocalPlayback = false)
                } else {
                    updated
                }
            }
            if (clearedStarting) {
                clearLocalPlaybackStartTimeout()
            }
            if (!prevPlaying && telemetry.isPlaying && _uiState.value.connectState.isLocalActiveSpeaker) {
                // Ensure Rust-initiated playback (e.g. Connect speaker takeover or remote Play)
                // acquires Android AudioFocus and starts the foreground playback service.
                PlaybackFocusCoordinator.requestFocusForPlayback()
            }
            if (prevPlaying != telemetry.isPlaying) {
                FerricWidgetUpdater.updateAll(appContext, _uiState.value)
                if (!prevPlaying && telemetry.isPlaying && presenceHeartbeatJob.get()?.isActive != true) {
                    startPresenceHeartbeat()
                }
                scope.launch(Dispatchers.IO) {
                    val snap = _uiState.value
                    val activeTrack = snap.activeDisplayTrack()
                    val shareActivity = _socialState.value.myProfile?.profile?.shareActivity != false
                    if (snap.activeDisplayIsPlaying() && activeTrack != null && shareActivity) {
                        runCatching {
                            core?.socialUpdatePresence(
                                activeTrack,
                                true,
                                _playbackProgress.value.positionMs.coerceAtLeast(0L).toULong(),
                            )
                        }
                    } else if (!snap.activeDisplayIsPlaying() && snap.connectState.isLocalActiveSpeaker) {
                        val stayOnline = appForeground.get()
                        runCatching {
                            if (activeTrack != null && shareActivity && stayOnline) {
                                core?.socialUpdatePresence(
                                    activeTrack,
                                    false,
                                    _playbackProgress.value.positionMs.coerceAtLeast(0L).toULong(),
                                )
                            } else {
                                core?.socialUpdateIdlePresenceEx(stayOnline, explicitPause = true)
                            }
                        }
                    } else if (!shareActivity && (appForeground.get() || snap.activeDisplayIsPlaying())) {
                        runCatching { core?.socialUpdateIdlePresence(true) }
                    }
                }
            } else if (telemetry.isPlaying) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastWidgetProgressPushMonoMs >= 1_000L && FerricWidgetUpdater.hasAnyWidgets(appContext)) {
                    lastWidgetProgressPushMonoMs = now
                    FerricWidgetUpdater.updateProgressOnly(appContext, _uiState.value, nextProg)
                }
            }
        }

        override fun onNowPlayingChanged(track: FfiTrack?) {
            val prevId = _uiState.value.currentTrack?.id
            if (track == null) {
                _playbackProgress.update { PlaybackProgress() }
            } else if (track.id != prevId) {
                _playbackProgress.update {
                    it.copy(
                        positionMs = 0L,
                        durationMs = track.durationMs.toLong().coerceAtLeast(0L),
                    )
                }
            }
            _uiState.update {
                val next = PlaybackStateReducer.applyNowPlaying(it, track)
                val clearedExhausted = if (track?.id != prevId) next.copy(queueExtendExhausted = false) else next
                if (track != null) clearedExhausted.copy(miniPlayerDismissed = false) else clearedExhausted
            }
            refreshQueueHistoryAsync()
            if (track != null) {
                scope.launch {
                    val handle = core ?: return@launch
                    val rec = runCatching { handle.listRecentSongs() }.getOrNull() ?: return@launch
                    _uiState.update { prev -> syncOpenRecentsDetail(prev.copy(recentTracks = rec), rec) }
                }
            }
            FerricWidgetUpdater.updateAll(appContext, _uiState.value)
            if (track != null) {
                if (track.id != prevId) {
                    extractCoverShadeAsync(track.thumbnailUrl)
                }
                if (_uiState.value.activeDisplayIsPlaying()) {
                    scope.launch(Dispatchers.IO) {
                        val shareActivity = _socialState.value.myProfile?.profile?.shareActivity != false
                        if (shareActivity) {
                            runCatching { core?.socialUpdatePresence(track, true, 0uL) }
                        } else {
                            runCatching { core?.socialUpdateIdlePresence(true) }
                        }
                    }
                }
            }
            if (track != null && track.id != prevId) {
                _uiState.update {
                    it.copy(
                        lyricsState = FfiLyricsState(
                            trackId = "",
                            lines = emptyList(),
                            sourceName = "",
                            isSynced = false,
                            offsetMs = 0L,
                            isLoading = false,
                        ),
                        videoStreams = FfiVideoStreamsState(
                            trackId = "",
                            videoId = track.youtubeVideoId.orEmpty(),
                            isOfficialMv = false,
                            options = emptyList(),
                            isLoading = false,
                        ),
                    )
                }
            }
        }

        override fun onQueueChanged(upNext: List<FfiTrack>) {
            _uiState.update { prev ->
                val curTrackId = prev.currentTrack?.id
                val exhausted = if (prev.isExtendingQueue &&
                    curTrackId == extendAttemptTrackId &&
                    upNext.size <= extendAttemptUpNextSize
                ) {
                    true
                } else if (upNext.size > extendAttemptUpNextSize || curTrackId != extendAttemptTrackId) {
                    false
                } else {
                    prev.queueExtendExhausted
                }
                prev.copy(
                    upNext = upNext,
                    isExtendingQueue = false,
                    queueExtendExhausted = exhausted,
                )
            }
            refreshQueueHistoryAsync()
        }

        private fun refreshQueueHistoryAsync() {
            val handle = core ?: return
            scope.launch {
                val hist = runCatching { handle.getQueueHistory(50u) }.getOrDefault(emptyList())
                _uiState.update { it.copy(queueHistory = hist) }
            }
        }

        override fun onLibraryChanged() {
            scope.launch {
                refreshLibraryInternal()
                refreshStorageAndStats(allowCelebration = true)
            }
        }

        override fun onPlaylistMigrated(oldId: String, newId: String) {
            scope.launch {
                _uiState.update { it.copy(lastMigratedPlaylist = oldId to newId) }
                if (_uiState.value.activeDetail?.id == oldId) {
                    openPlaylistDetail(newId, _uiState.value.detailSort)
                }
            }
        }

        override fun onHomeUpdated(home: FfiHomeState) {
            _uiState.update { it.copy(homeState = home) }
        }

        override fun onSearchResults(results: FfiSearchResults) {
            _uiState.update { it.copy(searchResults = results) }
            val handle = core ?: return
            scope.launch(Dispatchers.IO) {
                val recent = runCatching { handle.recentSearches() }.getOrDefault(emptyList())
                _uiState.update { it.copy(recentSearches = recent) }
            }
        }

        override fun onDetailLoaded(detail: FfiCollectionDetail) {
            if (detailOpenSeq.get() != expectedAsyncDetailSeq.get()) return
            val expectedId = expectedAsyncDetailId.get()
            if (expectedId != null && detail.id.trim() != expectedId) return
            _uiState.update {
                it.copy(
                    activeDetail = detail,
                    originalDetailTracks = detail.tracks,
                    detailSort = FfiDetailSort.ORIGINAL,
                )
            }
        }

        override fun onAccountsChanged(status: FfiAccountStatus) {
            _uiState.update { it.copy(accountStatus = status) }
        }

        override fun onLyricsLoaded(lyrics: FfiLyricsState) {
            _uiState.update { it.copy(lyricsState = lyrics) }
        }

        override fun onVideoStreamsLoaded(video: FfiVideoStreamsState) {
            _uiState.update { it.copy(videoStreams = video) }
        }

        override fun onConnectStateChanged(state: FfiConnectState) {
            var trackSwitchedId: String? = null
            var coverArtToExtract: String? = null
            var refreshWidgets = false
            var acquiredLocalSpeaker = false
            _uiState.update { prev ->
                trackSwitchedId = null
                coverArtToExtract = null
                refreshWidgets = false
                acquiredLocalSpeaker = false
                if (!prev.connectState.isLocalActiveSpeaker && state.isLocalActiveSpeaker) {
                    acquiredLocalSpeaker = true
                }
                val prevDisplay = prev.activeDisplayTrack()
                val prevPlaying = prev.activeDisplayIsPlaying()
                val activeRemote = if (!state.isLocalActiveSpeaker) {
                    state.peers.firstOrNull { it.connected && it.deviceId == state.activeSpeakerId }
                } else {
                    null
                }
                val nextBase = if (activeRemote != null && activeRemote.nowPlayingTitle.isNotBlank()) {
                    prev.copy(
                        connectState = state,
                        miniPlayerDismissed = false,
                        isStartingLocalPlayback = false,
                    )
                } else {
                    prev.copy(
                        connectState = state,
                        isStartingLocalPlayback = if (state.isLocalActiveSpeaker) prev.isStartingLocalPlayback else false,
                    )
                }
                val nextDisplay = nextBase.activeDisplayTrack()
                val nextPlaying = nextBase.activeDisplayIsPlaying()
                if (nextDisplay?.id != prevDisplay?.id || nextPlaying != prevPlaying ||
                    nextDisplay?.title != prevDisplay?.title
                ) {
                    refreshWidgets = true
                }
                if (activeRemote != null && activeRemote.nowPlayingTitle.isNotBlank()) {
                    coverArtToExtract = nextDisplay?.thumbnailUrl ?: activeRemote.nowPlayingThumbnailUrl
                }
                val nextId = nextDisplay?.id.orEmpty()
                if (nextDisplay?.id != prevDisplay?.id && !state.isLocalActiveSpeaker && nextId.isNotBlank()) {
                    trackSwitchedId = nextId
                    nextBase.copy(
                        lyricsState = FfiLyricsState(
                            trackId = "",
                            lines = emptyList(),
                            sourceName = "",
                            isSynced = false,
                            offsetMs = 0L,
                            isLoading = false,
                        ),
                        videoStreams = FfiVideoStreamsState(
                            trackId = "",
                            videoId = nextDisplay?.youtubeVideoId.orEmpty(),
                            isOfficialMv = false,
                            options = emptyList(),
                            isLoading = false,
                        ),
                    )
                } else {
                    nextBase
                }
            }
            if (coverArtToExtract != null) {
                extractCoverShadeAsync(coverArtToExtract)
            }
            if (refreshWidgets) {
                FerricWidgetUpdater.updateAll(appContext, _uiState.value)
            }
            updateRemoteProgressTicker(state)
            if (!refreshWidgets && !state.isLocalActiveSpeaker) {
                val peer = state.peers.firstOrNull {
                    it.connected && it.deviceId == state.activeSpeakerId
                }
                if (peer != null) {
                    val nowMono = android.os.SystemClock.elapsedRealtime()
                    if (nowMono - lastWidgetProgressPushMonoMs >= 400L && FerricWidgetUpdater.hasAnyWidgets(appContext)) {
                        lastWidgetProgressPushMonoMs = nowMono
                        // Use the drift-corrected anchor position computed by the remote ticker so the
                        // widget minute/second counter follows desktop playback without stalling.
                        FerricWidgetUpdater.updateProgressOnly(appContext, _uiState.value, _playbackProgress.value)
                    }
                }
            }
            if (!state.isLocalActiveSpeaker) {
                clearLocalPlaybackStartTimeout()
            }
            if (acquiredLocalSpeaker && _uiState.value.isPlaying) {
                PlaybackFocusCoordinator.requestFocusForPlayback()
            } else if (!state.isLocalActiveSpeaker && state.enabled && appForeground.get()) {
                val activeRemotePlaying = state.peers.any {
                    it.connected && it.deviceId == state.activeSpeakerId && it.isPlaying
                }
                if (activeRemotePlaying && !dev.livelydesk.ferric.playback.FerricPlaybackService.isForegroundActive) {
                    PlaybackFocusCoordinator.ensureServiceRunningForRemoteMirror()
                }
            }
            if (trackSwitchedId != null) {
                loadLyricsForCurrent()
            }
            if (!state.enabled) {
                nsdHelper.shutdown()
            } else if (state.localTcpPort.toInt() >= 1024) {
                nsdHelper.syncRegistration(
                    deviceId = state.localDeviceId,
                    deviceName = state.localDeviceName,
                    tcpPort = state.localTcpPort.toInt(),
                    roomTagsHex = state.roomTagsHex,
                )
            }
        }

        override fun onDownloadProgress(trackId: String, percent: UByte) {
            _uiState.update { prev ->
                prev.copy(
                    downloadProgress = applyDownloadProgressUpdate(prev.downloadProgress, trackId, percent),
                )
            }
        }

        override fun onUpdateDownloadProgress(tag: String, percent: Int) {
            _uiState.update { prev ->
                val cur = prev.updateInstallState
                if (cur !is ApkInstallStatus.Downloading || cur.tag != tag) {
                    return@update prev
                }
                val normalized = if (percent < 0) null else percent.coerceIn(0, 100)
                prev.copy(updateInstallState = cur.copy(percent = normalized))
            }
        }

        override fun onSpotifyAuthExpired() {
            if (!_uiState.value.accountStatus.spotifyConnected) return
            silentSpotifyRefresher.triggerRefresh()
        }

        override fun onToast(message: String) {
            val lower = message.lowercase()
            val isPlaybackFailureToast = lower.startsWith("playback failed:") ||
                lower.startsWith("could not start stream resolver") ||
                lower.contains("is stored locally on the other device") ||
                lower.contains("no playable stream source") ||
                lower.contains("no playable audio format") ||
                lower.contains("end of queue") ||
                lower.contains("sleep timer finished") ||
                lower.contains("play this song") ||
                lower.contains("play audio") ||
                lower.contains("this audio file isn't supported") ||
                lower.contains("audio chunk returned http") ||
                lower.contains("stream unavailable")
            val isDetailLoadFailureToast = expectedAsyncDetailSeq.get() != 0L &&
                expectedAsyncDetailSeq.get() == detailOpenSeq.get() &&
                _uiState.value.activeDetail == null &&
                (
                    lower.contains("preview shared playlist") ||
                        lower.contains("load spotify playlist") ||
                        lower.contains("load playlist") ||
                        lower.contains("load collection") ||
                        lower.contains("could not load")
                    )
            if (isDetailLoadFailureToast) {
                expectedAsyncDetailSeq.set(0L)
            }
            var clearedStarting = false
            _uiState.update { prev ->
                val nextFailCount = if (isDetailLoadFailureToast) {
                    prev.detailLoadFailureCount + 1L
                } else {
                    prev.detailLoadFailureCount
                }
                if (isPlaybackFailureToast && prev.isStartingLocalPlayback && !prev.isPlaying) {
                    clearedStarting = true
                    prev.copy(
                        statusMessage = message,
                        isStartingLocalPlayback = false,
                        detailLoadFailureCount = nextFailCount,
                    )
                } else {
                    prev.copy(
                        statusMessage = message,
                        detailLoadFailureCount = nextFailCount,
                    )
                }
            }
            if (clearedStarting) {
                clearLocalPlaybackStartTimeout()
            }
        }
    }

    private fun extractCoverShadeAsync(artUrl: String?) {
        if (artUrl == lastExtractedArtUrl) return
        lastExtractedArtUrl = artUrl
        val gen = lifecycleGen.get()
        scope.launch {
            val colors = CoverShadeExtractor.extract(appContext, artUrl)
            if (gen != lifecycleGen.get()) return@launch
            _uiState.update { it.copy(coverShade = colors) }
            if (FerricWidgetUpdater.hasAnyWidgets(appContext)) {
                FerricWidgetUpdater.updateAll(appContext, _uiState.value, persistToPrefs = false)
            }
        }
    }

    fun bootstrapLibrary() {
        if (!bootstrapped.compareAndSet(false, true)) return
        val myGen = lifecycleGen.get()
        scope.launch {
            val handle = getOrCreateCore() ?: run {
                bootstrapped.set(false)
                return@launch
            }
            if (myGen != lifecycleGen.get()) return@launch
            try {
                handle.seedDemoIfEmpty()
                if (myGen != lifecycleGen.get()) return@launch
                refreshLibraryInternal()
                val accounts = handle.getAccountStatus()
                val persistedSpDc = runCatching { handle.getSpotifyWebCookieForRefresh() }.getOrNull()
                if (!persistedSpDc.isNullOrBlank()) {
                    cachedSpotifySpDc = persistedSpDc
                }
                val recentSearches = handle.recentSearches()
                var theme = handle.getTheme()
                // On fresh Android install (or first launch of the Liquid Glass overhaul), default
                // to Liquid Glass once while preserving any explicit user preset choice thereafter.
                val prefs = appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
                if (!prefs.getBoolean("liquid_glass_v2_default_applied", false)) {
                    prefs.edit().putBoolean("liquid_glass_v2_default_applied", true).apply()
                    if (theme.name.equals("AMOLED Black", ignoreCase = true) ||
                        theme.name.equals("Liquid Glass", ignoreCase = true)
                    ) {
                        theme = runCatching { handle.applyThemePreset("Liquid Glass") }.getOrDefault(theme)
                    }
                }
                val userVol = if (prefs.contains("user_local_volume")) {
                    prefs.getFloat("user_local_volume", 1.0f).coerceIn(0f, 1.5f)
                } else {
                    prefs.edit().putFloat("user_local_volume", 1.0f).apply()
                    1.0f
                }
                runCatching { handle.setVolume(userVol) }
                val eq = handle.getEq()
                val eqPresets = handle.listEqPresets()
                val autoEq = handle.searchAutoeq("")
                val dsp = handle.getDsp()
                val connect = handle.getConnectState()
                val tzOffsetSecs = (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L)
                val stats = runCatching { handle.getListeningStats(tzOffsetSecs) }.getOrNull()
                val autoCheckUpdates = prefs.getBoolean(PREF_AUTO_CHECK_UPDATES, true)
                if (myGen != lifecycleGen.get()) return@launch
                _uiState.update {
                    it.copy(
                        accountStatus = accounts,
                        recentSearches = recentSearches,
                        themeConfig = theme,
                        eqConfig = eq,
                        eqPresets = eqPresets,
                        autoEqProfiles = autoEq,
                        dspSettings = dsp,
                        localVolume = userVol,
                        connectState = connect,
                        listeningStats = stats ?: it.listeningStats,
                        autoCheckUpdates = autoCheckUpdates,
                        isReady = true,
                    )
                }
                syncStreakAndWidgets(stats?.currentStreakDays?.toInt() ?: 0)
                if (connect.enabled && connect.localTcpPort.toInt() >= 1024) {
                    nsdHelper.syncRegistration(
                        deviceId = connect.localDeviceId,
                        deviceName = connect.localDeviceName,
                        tcpPort = connect.localTcpPort.toInt(),
                        roomTagsHex = connect.roomTagsHex,
                    )
                } else if (!connect.enabled) {
                    nsdHelper.shutdown()
                }
                handle.loadHome(forceRefresh = false, moodIdx = null)
                triggerStartupUpdateCheckIfEnabled(handle)
                maybeRefreshSpotifyProactively()
                startPresenceHeartbeat()
            } catch (err: Throwable) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                bootstrapped.set(false)
                _uiState.update { it.copy(statusMessage = "Init failed: ${err.message}") }
            }
        }
    }

    fun getOrCreateCore(): FerricMobileCore? {
        core?.let { return it }
        return synchronized(coreLock) {
            core?.let { return it }
            try {
                NativeBridge.ensureInitialized(appContext)
                val dataDir = File(appContext.filesDir, "ferric").apply { mkdirs() }
                val cacheDir = File(appContext.cacheDir, "ferric").apply { mkdirs() }
                val created = FerricMobileCore(
                    dataDir = dataDir.absolutePath,
                    cacheDir = cacheDir.absolutePath,
                    deviceId = stableDeviceId(),
                    deviceName = friendlyDeviceName(),
                    cipher = KeystoreVault(),
                    contentOpener = AndroidContentOpener(appContext.contentResolver),
                    sink = eventSink,
                )
                core = created
                if (registeredNetworkCallback == null) {
                    registerConnectNetworkCallback()
                }
                created
            } catch (err: Throwable) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                _uiState.update { it.copy(statusMessage = "Rust core failed: ${err.message}") }
                null
            }
        }
    }

    fun ensureAudioStartedSync(): Boolean {
        val handle = getOrCreateCore() ?: return false
        return try {
            handle.ensureAudioStarted()
            true
        } catch (err: Throwable) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            _uiState.update { it.copy(statusMessage = "Audio start failed: ${err.message}") }
            false
        }
    }

    fun setAppForeground(foreground: Boolean) {
        val changed = appForeground.getAndSet(foreground) != foreground
        if (_uiState.value.connectState.enabled) {
            nsdHelper.setAppForeground(foreground)
        }
        if (changed) {
            scope.launch { core?.setConnectForeground(foreground) }
            if (!foreground) {
                if (!FerricWidgetUpdater.hasAnyWidgets(appContext)) {
                    remoteTickerKey = ""
                    replaceJob(remoteProgressJob, null)
                }
            } else {
                refreshOutputRoute()
                updateRemoteProgressTicker(_uiState.value.connectState)
            }
        }
    }

    // --- Playback & Queue ---

    fun playTrack(trackId: String) {
        val isLocal = _uiState.value.connectState.isLocalActiveSpeaker
        if (isLocal && !PlaybackFocusCoordinator.requestFocusForPlayback()) {
            return
        }
        _uiState.update {
            it.copy(
                miniPlayerDismissed = false,
                isStartingLocalPlayback = isLocal,
            )
        }
        if (isLocal) armLocalPlaybackStartTimeout() else clearLocalPlaybackStartTimeout()
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore()
            if (handle == null) {
                clearLocalPlaybackStartTimeout()
                _uiState.update { it.copy(isStartingLocalPlayback = false) }
                return@launch
            }
            runCatching { handle.playTrack(trackId) }
                .onFailure { err ->
                    clearLocalPlaybackStartTimeout()
                    _uiState.update {
                        it.copy(
                            isStartingLocalPlayback = false,
                            statusMessage = humanizeUiError(err.message, context = "play this song"),
                        )
                    }
                }
        }
    }

    fun playQueue(tracks: List<FfiTrack>, startIndex: Int, context: String) {
        if (tracks.isEmpty()) return
        val isLocal = _uiState.value.connectState.isLocalActiveSpeaker
        if (isLocal && !PlaybackFocusCoordinator.requestFocusForPlayback()) {
            return
        }
        _uiState.update {
            it.copy(
                miniPlayerDismissed = false,
                isStartingLocalPlayback = isLocal,
            )
        }
        if (isLocal) armLocalPlaybackStartTimeout() else clearLocalPlaybackStartTimeout()
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore()
            if (handle == null) {
                clearLocalPlaybackStartTimeout()
                _uiState.update { it.copy(isStartingLocalPlayback = false) }
                return@launch
            }
            val idx = startIndex.coerceIn(0, tracks.lastIndex).toUInt()
            runCatching { handle.playQueue(tracks, idx, context) }
                .onFailure { err ->
                    clearLocalPlaybackStartTimeout()
                    _uiState.update {
                        it.copy(
                            isStartingLocalPlayback = false,
                            statusMessage = humanizeUiError(err.message, context = "play this song"),
                        )
                    }
                }
        }
    }

    fun shuffleQueue(tracks: List<FfiTrack>, context: String) {
        if (tracks.isEmpty()) return
        val isLocal = _uiState.value.connectState.isLocalActiveSpeaker
        if (isLocal && !PlaybackFocusCoordinator.requestFocusForPlayback()) {
            return
        }
        _uiState.update {
            it.copy(
                miniPlayerDismissed = false,
                isStartingLocalPlayback = isLocal,
            )
        }
        if (isLocal) armLocalPlaybackStartTimeout() else clearLocalPlaybackStartTimeout()
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore()
            if (handle == null) {
                clearLocalPlaybackStartTimeout()
                _uiState.update { it.copy(isStartingLocalPlayback = false) }
                return@launch
            }
            val shuffled = tracks.shuffled()
            runCatching { handle.playQueue(shuffled, 0u, context) }
                .onFailure { err ->
                    clearLocalPlaybackStartTimeout()
                    _uiState.update {
                        it.copy(
                            isStartingLocalPlayback = false,
                            statusMessage = humanizeUiError(err.message, context = "play this song"),
                        )
                    }
                }
        }
    }

    fun stopAndDismissMiniPlayer() {
        clearLocalPlaybackStartTimeout()
        PlaybackFocusCoordinator.onExplicitPause()
        PlaybackFocusCoordinator.abandonFocus()
        val prevState = _uiState.value
        val wasLocalPlaying = prevState.connectState.isLocalActiveSpeaker && prevState.isPlaying
        val prevProgress = _playbackProgress.value
        prevState.activeDisplayTrack()?.let { prev ->
            dev.livelydesk.ferric.widget.FerricWidgetPrefs.saveLastTrack(
                appContext,
                dev.livelydesk.ferric.widget.CachedWidgetTrack(
                    trackId = prev.id,
                    title = prev.title,
                    artist = prev.artist,
                    album = prev.album,
                    thumbnailUrl = prev.thumbnailUrl,
                    durationMs = prevProgress.durationMs.coerceAtLeast(prev.durationMs.toLong()).coerceAtLeast(prevState.durationMs).coerceAtLeast(0L),
                    liked = prev.liked || prevState.likedTracks.any { it.id == prev.id },
                    lastPositionMs = prevProgress.positionMs.coerceAtLeast(0L),
                    accentArgb = prevState.coverShade.accent.toArgb(),
                ),
            )
        }
        _uiState.update {
            it.copy(
                miniPlayerDismissed = true,
                isPlaying = false,
                isStartingLocalPlayback = false,
                currentTrack = null,
                queueHistory = emptyList(),
                upNext = emptyList(),
                isExtendingQueue = false,
                queueExtendExhausted = false,
            )
        }
        _playbackProgress.update { PlaybackProgress() }
        FerricWidgetUpdater.updateAll(appContext, _uiState.value)
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore()
            runCatching { handle?.stopPlayback() }
            if (wasLocalPlaying) {
                runCatching {
                    handle?.socialUpdateIdlePresenceEx(
                        online = appForeground.get(),
                        explicitPause = true,
                    )
                }
            }
        }
    }

    fun extendQueueUpNext(manual: Boolean = false) {
        val snap = _uiState.value
        if (snap.isExtendingQueue || snap.currentTrack == null) return
        if (!manual && snap.queueExtendExhausted) return
        extendAttemptTrackId = snap.currentTrack.id
        extendAttemptUpNextSize = snap.upNext.size
        _uiState.update {
            it.copy(
                isExtendingQueue = true,
                queueExtendExhausted = if (manual) false else it.queueExtendExhausted,
            )
        }
        scope.launch {
            val handle = getOrCreateCore()
            val started = handle?.let {
                runCatching { it.extendQueueUpNext() }.getOrDefault(false)
            } ?: false
            if (!started) {
                _uiState.update { it.copy(isExtendingQueue = false, queueExtendExhausted = true) }
            }
        }
    }

    fun refreshQueueUpNext() {
        val snap = _uiState.value
        if (snap.activeDisplayTrack() == null) return
        val isLocal = snap.connectState.isLocalActiveSpeaker
        if (isLocal) {
            extendAttemptTrackId = snap.currentTrack?.id
            extendAttemptUpNextSize = -1
            _uiState.update { it.copy(isExtendingQueue = true, queueExtendExhausted = false) }
        }
        scope.launch {
            val handle = getOrCreateCore()
            val started = handle?.let {
                runCatching { it.refreshQueueUpNext() }.getOrDefault(false)
            } ?: false
            if (isLocal && !started) {
                _uiState.update { it.copy(isExtendingQueue = false) }
            }
        }
    }

    suspend fun fetchTrackLyrics(track: FfiTrack): Result<FfiLyricsState> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatchingCancelSafe {
                val handle = getOrCreateCore() ?: error("Audio engine is still starting")
                handle.fetchTrackLyrics(track)
            }
        }

    suspend fun exportTrackAudioClipWav(
        track: FfiTrack,
        startMs: Long,
        durationMs: Long,
        outputWavPath: String,
    ): Result<Long> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatchingCancelSafe {
            val handle = getOrCreateCore() ?: error("Audio engine is still starting")
            handle.exportTrackAudioClipWav(
                track = track,
                startMs = startMs.coerceAtLeast(0L).toULong(),
                durationMs = durationMs.coerceIn(5_000L, 65_000L).toULong(),
                outputWavPath = outputWavPath,
            ).toLong()
        }
    }

    private fun tryPlayResumeCandidate(handle: FerricMobileCore, candidates: List<String>): Boolean {
        val cachedWidget = dev.livelydesk.ferric.widget.FerricWidgetPrefs.loadLastTrack(appContext)
        for (id in candidates) {
            if (runCatching { handle.playTrack(id) }.isSuccess) {
                _uiState.update { it.copy(miniPlayerDismissed = false) }
                return true
            }
            if (cachedWidget != null && cachedWidget.trackId == id) {
                val fallbackTrack = reconstructFfiTrackFromWidgetCache(cachedWidget)
                if (fallbackTrack != null &&
                    runCatching { handle.playQueue(listOf(fallbackTrack), 0u, "Widget Resume") }.isSuccess
                ) {
                    _uiState.update { it.copy(miniPlayerDismissed = false) }
                    return true
                }
            }
        }
        return false
    }

    private fun buildResumeCandidates(state: PlaybackUiState): List<String> = resolveResumeCandidateIds(
        currentTrackId = state.currentTrack?.id,
        cachedWidgetTrackId = dev.livelydesk.ferric.widget.FerricWidgetPrefs.loadLastTrack(appContext)?.trackId,
        recentFirstId = state.recentTracks.firstOrNull()?.id,
        libraryFirstId = state.tracks.firstOrNull()?.id,
    )

    fun togglePlayPause() {
        val state = _uiState.value
        val remotePlaying = if (!state.connectState.isLocalActiveSpeaker) {
            state.connectState.peers.firstOrNull {
                it.connected && it.deviceId == state.connectState.activeSpeakerId
            }?.isPlaying ?: state.isPlaying
        } else {
            state.isPlaying
        }
        if (state.connectState.isLocalActiveSpeaker && state.isStartingLocalPlayback && !state.isPlaying) {
            clearLocalPlaybackStartTimeout()
            PlaybackFocusCoordinator.onExplicitPause()
            _uiState.update { it.copy(isStartingLocalPlayback = false) }
            pauseInternal()
            return
        }
        if (remotePlaying) {
            clearLocalPlaybackStartTimeout()
            PlaybackFocusCoordinator.onExplicitPause()
            _uiState.update { it.copy(isStartingLocalPlayback = false) }
        } else if (state.connectState.isLocalActiveSpeaker) {
            if (!PlaybackFocusCoordinator.requestFocusForPlayback()) return
        }
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore() ?: return@launch
            val liveCurrentId = runCatching { handle.getCurrentTrack()?.id }.getOrNull()
            if (shouldResumeLocalTrackOnPlay(state.connectState.isLocalActiveSpeaker, liveCurrentId)) {
                val candidates = buildResumeCandidates(_uiState.value)
                if (tryPlayResumeCandidate(handle, candidates)) {
                    return@launch
                }
            }
            runCatching { handle.togglePlayPause() }
        }
    }

    fun play() {
        val isLocal = _uiState.value.connectState.isLocalActiveSpeaker
        if (isLocal && !PlaybackFocusCoordinator.requestFocusForPlayback()) return
        playInternal()
    }

    fun pause() {
        clearLocalPlaybackStartTimeout()
        PlaybackFocusCoordinator.onExplicitPause()
        _uiState.update { it.copy(isStartingLocalPlayback = false) }
        pauseInternal()
    }

    internal fun playInternal() {
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore() ?: return@launch
            val state = _uiState.value
            val liveCurrentId = runCatching { handle.getCurrentTrack()?.id }.getOrNull()
            if (shouldResumeLocalTrackOnPlay(state.connectState.isLocalActiveSpeaker, liveCurrentId)) {
                val candidates = buildResumeCandidates(state)
                if (tryPlayResumeCandidate(handle, candidates)) {
                    return@launch
                }
            }
            runCatching { handle.play() }
        }
    }

    internal fun pauseInternal() {
        scope.launch(playbackControlDispatcher) { core?.pause() }
    }

    internal fun pauseLocalOnly() {
        if (!_uiState.value.connectState.isLocalActiveSpeaker) return
        clearLocalPlaybackStartTimeout()
        _uiState.update { it.copy(isStartingLocalPlayback = false) }
        scope.launch(playbackControlDispatcher) { core?.pause() }
    }

    internal fun pauseLocalOnlySync() {
        if (!_uiState.value.connectState.isLocalActiveSpeaker) return
        clearLocalPlaybackStartTimeout()
        _uiState.update { it.copy(isStartingLocalPlayback = false) }
        runCatching { core?.pause() }
    }

    private fun hydrateWidgetCoreMinimalSync(handle: FerricMobileCore) {
        if (_uiState.value.isReady) return
        runCatching { handle.seedDemoIfEmpty() }
        val prefs = appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
        if (prefs.contains("user_local_volume")) {
            val userVol = prefs.getFloat("user_local_volume", 1.0f).coerceIn(0f, 1.5f)
            runCatching { handle.setVolume(userVol) }
        }
        val connect = runCatching { handle.getConnectState() }.getOrNull()
        val recent = runCatching { handle.listRecentSongs() }.getOrDefault(emptyList())
        val songs = runCatching { handle.listSongs("") }.getOrDefault(emptyList())
        val liked = runCatching { handle.listLikedSongs() }.getOrDefault(emptyList())
        val currentRes = runCatching { handle.getCurrentTrack() }
        _uiState.update { prev ->
            prev.copy(
                connectState = connect ?: prev.connectState,
                recentTracks = if (recent.isNotEmpty()) recent else prev.recentTracks,
                tracks = if (songs.isNotEmpty()) songs else prev.tracks,
                likedTracks = if (liked.isNotEmpty()) liked else prev.likedTracks,
                currentTrack = if (currentRes.isSuccess) currentRes.getOrNull() else prev.currentTrack,
            )
        }
    }

    suspend fun handleWidgetTogglePlayPauseSuspend(startService: Boolean = true): Boolean =
        withContext(playbackControlDispatcher) {
            val handle = getOrCreateCore() ?: return@withContext false
            hydrateWidgetCoreMinimalSync(handle)
            val state = _uiState.value
            val isLocal = state.connectState.isLocalActiveSpeaker
            val wasPlaying = state.activeDisplayIsPlaying()
            if (wasPlaying) {
                PlaybackFocusCoordinator.onExplicitPause()
            } else if (isLocal) {
                if (!PlaybackFocusCoordinator.requestFocusForPlayback(startService = startService)) {
                    return@withContext false
                }
            }
            val liveCurrentId = runCatching { handle.getCurrentTrack()?.id }.getOrNull()
            if (shouldResumeLocalTrackOnPlay(isLocal, liveCurrentId)) {
                val candidates = buildResumeCandidates(state)
                if (tryPlayResumeCandidate(handle, candidates)) {
                    return@withContext true
                }
                // Empty local queue with no resume candidates: do not report playback dispatched
                // so FerricPlaybackService cleanly demotes the placeholder FGS notification.
                return@withContext false
            }
            val ok = runCatching { handle.togglePlayPause() }.isSuccess
            ok && !wasPlaying
        }

    suspend fun handleWidgetNextSuspend(startService: Boolean = true): Boolean =
        withContext(playbackControlDispatcher) {
            val handle = getOrCreateCore() ?: return@withContext false
            hydrateWidgetCoreMinimalSync(handle)
            val state = _uiState.value
            val isLocal = state.connectState.isLocalActiveSpeaker
            if (isLocal) {
                if (!PlaybackFocusCoordinator.requestFocusForPlayback(startService = startService)) {
                    return@withContext false
                }
            }
            val liveCurrentId = runCatching { handle.getCurrentTrack()?.id }.getOrNull()
            if (shouldResumeLocalTrackOnPlay(isLocal, liveCurrentId)) {
                val candidates = buildResumeCandidates(state)
                if (tryPlayResumeCandidate(handle, candidates)) {
                    return@withContext true
                }
                return@withContext false
            }
            runCatching { handle.next() }.isSuccess
        }

    suspend fun handleWidgetPrevSuspend(startService: Boolean = true): Boolean =
        withContext(playbackControlDispatcher) {
            val handle = getOrCreateCore() ?: return@withContext false
            hydrateWidgetCoreMinimalSync(handle)
            val state = _uiState.value
            val isLocal = state.connectState.isLocalActiveSpeaker
            if (isLocal) {
                if (!PlaybackFocusCoordinator.requestFocusForPlayback(startService = startService)) {
                    return@withContext false
                }
                if (_playbackProgress.value.positionMs > 3_500L) {
                    _playbackProgress.update { it.copy(positionMs = 0L) }
                    _uiState.update { it.copy(seekSyncNonce = it.seekSyncNonce + 1L) }
                }
            }
            val liveCurrentId = runCatching { handle.getCurrentTrack()?.id }.getOrNull()
            if (shouldResumeLocalTrackOnPlay(isLocal, liveCurrentId)) {
                val candidates = buildResumeCandidates(state)
                if (tryPlayResumeCandidate(handle, candidates)) {
                    return@withContext true
                }
                return@withContext false
            }
            runCatching { handle.prev() }.isSuccess
        }

    suspend fun handleWidgetLikeSuspend(fallbackTrackId: String?) {
        withContext(Dispatchers.IO) {
            val handle = getOrCreateCore() ?: return@withContext
            hydrateWidgetCoreMinimalSync(handle)
            val st = _uiState.value
            val trackId = st.activeDisplayTrack()?.id
                ?: st.recentTracks.firstOrNull()?.id
                ?: fallbackTrackId
                ?: return@withContext
            val liked = runCatching { handle.toggleLike(trackId) }.getOrNull() ?: return@withContext
            _uiState.update { cur ->
                val curTrack = cur.currentTrack?.let { c -> if (c.id == trackId) c.copy(liked = liked) else c }
                val nextRecent = cur.recentTracks.map { r -> if (r.id == trackId) r.copy(liked = liked) else r }
                val nextLiked = if (liked) {
                    if (cur.likedTracks.any { it.id == trackId }) {
                        cur.likedTracks.map { if (it.id == trackId) it.copy(liked = true) else it }
                    } else {
                        val target = cur.activeDisplayTrack()?.takeIf { it.id == trackId }
                            ?: nextRecent.firstOrNull { it.id == trackId }
                        if (target != null) listOf(target.copy(liked = true)) + cur.likedTracks else cur.likedTracks
                    }
                } else {
                    cur.likedTracks.filterNot { it.id == trackId }
                }
                cur.copy(currentTrack = curTrack, recentTracks = nextRecent, likedTracks = nextLiked)
            }
            dev.livelydesk.ferric.widget.FerricWidgetPrefs.updateLastTrackLiked(appContext, trackId, liked)
            FerricWidgetUpdater.updateAllSync(appContext, _uiState.value, forceStopped = false)
        }
    }

    fun next() {
        val state = _uiState.value
        if (state.connectState.isLocalActiveSpeaker &&
            !PlaybackFocusCoordinator.requestFocusForPlayback()
        ) {
            return
        }
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore() ?: return@launch
            val liveCurrentId = runCatching { handle.getCurrentTrack()?.id }.getOrNull()
            if (shouldResumeLocalTrackOnPlay(state.connectState.isLocalActiveSpeaker, liveCurrentId)) {
                val candidates = buildResumeCandidates(_uiState.value)
                if (tryPlayResumeCandidate(handle, candidates)) {
                    return@launch
                }
            }
            runCatching { handle.next() }
        }
    }

    fun prev() {
        val state = _uiState.value
        if (state.connectState.isLocalActiveSpeaker) {
            if (!PlaybackFocusCoordinator.requestFocusForPlayback()) return
            if (_playbackProgress.value.positionMs > 3_500L) {
                _playbackProgress.update { it.copy(positionMs = 0L) }
                _uiState.update { it.copy(seekSyncNonce = it.seekSyncNonce + 1L) }
            }
        }
        scope.launch(playbackControlDispatcher) {
            val handle = getOrCreateCore() ?: return@launch
            val liveCurrentId = runCatching { handle.getCurrentTrack()?.id }.getOrNull()
            if (shouldResumeLocalTrackOnPlay(state.connectState.isLocalActiveSpeaker, liveCurrentId)) {
                val candidates = buildResumeCandidates(_uiState.value)
                if (tryPlayResumeCandidate(handle, candidates)) {
                    return@launch
                }
            }
            runCatching { handle.prev() }
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        val nowMono = android.os.SystemClock.elapsedRealtime()
        if (!_uiState.value.connectState.isLocalActiveSpeaker) {
            pendingRemoteSeekTargetMs = clamped
            pendingRemoteSeekHoldUntilMonoMs = nowMono + 1_600L
            remoteAnchorPosMs = clamped
            remoteAnchorMonoMs = nowMono
        }
        _playbackProgress.update { it.copy(positionMs = clamped) }
        _uiState.update { it.copy(seekSyncNonce = it.seekSyncNonce + 1L) }
        scope.launch { core?.seekMs(clamped.toULong()) }
    }

    fun setDucking(duck: Boolean) {
        scope.launch(playbackControlDispatcher) { core?.setDucking(duck) }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(0, 720)
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            handle.setSleepTimerMinutes(clamped.toUInt())
            val rem = handle.getSleepTimerRemainingSecs().toLong().coerceAtLeast(0L)
            _uiState.update { it.copy(sleepTimerRemainingSecs = rem) }
            restartSleepTimerPoller(rem > 0L)
        }
    }

    private fun restartSleepTimerPoller(active: Boolean) {
        if (!active) {
            replaceJob(sleepTimerPollJob, null)
            return
        }
        replaceJob(
            sleepTimerPollJob,
            scope.launch {
                while (true) {
                    delay(1_000L)
                    val rem = runCatching { core?.getSleepTimerRemainingSecs()?.toLong() ?: 0L }.getOrDefault(0L)
                    _uiState.update { it.copy(sleepTimerRemainingSecs = rem) }
                    if (rem <= 0L) break
                }
            },
        )
    }

    private fun updateRemoteProgressTicker(connectState: FfiConnectState) {
        if (connectState.isLocalActiveSpeaker) {
            remoteTickerKey = ""
            replaceJob(remoteProgressJob, null)
            return
        }
        val peer = connectState.peers.firstOrNull {
            it.connected && it.deviceId == connectState.activeSpeakerId
        }
        if (peer == null) {
            remoteTickerKey = ""
            replaceJob(remoteProgressJob, null)
            return
        }

        val durMs = peer.durationMs.toLong().coerceAtLeast(0L)
        val anchorWall = peer.anchorUtcMs
        val driftAtReceive = if (peer.isPlaying && anchorWall > 0L) {
            (System.currentTimeMillis() - anchorWall).coerceIn(0L, 120_000L)
        } else {
            0L
        }
        val basePos = (peer.positionMs.toLong() + driftAtReceive).let { raw ->
            if (durMs > 0L) raw.coerceIn(0L, durMs) else raw.coerceAtLeast(0L)
        }
        val nowMono = android.os.SystemClock.elapsedRealtime()
        val inSeekHold = nowMono < pendingRemoteSeekHoldUntilMonoMs &&
            kotlin.math.abs(basePos - pendingRemoteSeekTargetMs) > 1_200L
        if (!inSeekHold) {
            pendingRemoteSeekHoldUntilMonoMs = 0L
            remoteAnchorPosMs = basePos
            remoteAnchorMonoMs = nowMono
            remoteDurationMs = durMs
            _playbackProgress.update { prev ->
                prev.copy(positionMs = basePos, durationMs = durMs)
            }
        } else {
            remoteDurationMs = durMs
        }

        val nextKey = "${peer.deviceId}|${peer.activeTrackId.orEmpty()}|${peer.isPlaying}|$durMs"
        // Keep ticking in the background when a home-screen widget is mirroring remote (desktop) playback.
        if (!peer.isPlaying || (!appForeground.get() && !FerricWidgetUpdater.hasAnyWidgets(appContext))) {
            remoteTickerKey = ""
            replaceJob(remoteProgressJob, null)
            return
        }
        if (nextKey == remoteTickerKey && remoteProgressJob.get()?.isActive == true) {
            return
        }
        remoteTickerKey = nextKey
        replaceJob(
            remoteProgressJob,
            scope.launch {
            while (true) {
                delay(if (appForeground.get()) 200L else 1_000L)
                val latest = _uiState.value.connectState
                if (latest.isLocalActiveSpeaker) break
                val livePeer = latest.peers.firstOrNull {
                    it.connected && it.deviceId == latest.activeSpeakerId
                } ?: break
                if (!livePeer.isPlaying) break
                val elapsed = (android.os.SystemClock.elapsedRealtime() - remoteAnchorMonoMs).coerceAtLeast(0L)
                val liveDur = remoteDurationMs
                val nextPos = (remoteAnchorPosMs + elapsed).let { p ->
                    if (liveDur > 0L) p.coerceIn(0L, liveDur) else p
                }
                val nextProg = PlaybackProgress(positionMs = nextPos, durationMs = liveDur, spectrumBins = _playbackProgress.value.spectrumBins)
                _playbackProgress.value = nextProg
                val nowMono = android.os.SystemClock.elapsedRealtime()
                if (nowMono - lastWidgetProgressPushMonoMs >= 1_000L && FerricWidgetUpdater.hasAnyWidgets(appContext)) {
                    lastWidgetProgressPushMonoMs = nowMono
                    FerricWidgetUpdater.updateProgressOnly(appContext, _uiState.value, nextProg)
                }
            }
            },
        )
    }

    fun toggleShuffle() {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            val enabled = handle.toggleShuffle()
            _uiState.update { it.copy(shuffle = enabled) }
        }
    }

    fun cycleRepeat() {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            val nextMode = handle.cycleRepeat()
            _uiState.update { it.copy(repeatMode = nextMode) }
        }
    }

    fun playNext(track: FfiTrack) {
        scope.launch { getOrCreateCore()?.playNext(track) }
    }

    fun appendToQueue(track: FfiTrack) {
        scope.launch { getOrCreateCore()?.appendToQueue(track) }
    }

    fun jumpToUpcoming(offset: Int) {
        if (offset < 0) return
        if (_uiState.value.connectState.isLocalActiveSpeaker &&
            !PlaybackFocusCoordinator.requestFocusForPlayback()
        ) {
            return
        }
        scope.launch(playbackControlDispatcher) { runCatching { getOrCreateCore()?.jumpToUpcoming(offset.toUInt()) } }
    }

    fun jumpToQueueHistory(index: Int) {
        if (index < 0) return
        if (_uiState.value.connectState.isLocalActiveSpeaker &&
            !PlaybackFocusCoordinator.requestFocusForPlayback()
        ) {
            return
        }
        scope.launch(playbackControlDispatcher) { runCatching { getOrCreateCore()?.jumpToHistory(index.toUInt()) } }
    }

    fun moveQueueItemUp(offset: Int) {
        if (offset <= 0) return
        scope.launch { getOrCreateCore()?.moveQueueItemUp(offset.toUInt()) }
    }

    fun moveQueueItemDown(offset: Int) {
        if (offset < 0) return
        scope.launch { getOrCreateCore()?.moveQueueItemDown(offset.toUInt()) }
    }

    fun removeQueueItem(offset: Int) {
        if (offset < 0) return
        scope.launch { getOrCreateCore()?.removeQueueItem(offset.toUInt()) }
    }

    fun clearUpNext() {
        scope.launch { getOrCreateCore()?.clearUpNext() }
    }

    fun saveQueueAsPlaylist(name: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.saveQueueAsPlaylist(name) }
                .onSuccess { pl -> _uiState.update { it.copy(statusMessage = "Saved queue as \"${pl.name}\"") } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun buildQueueShareText(onReady: (String) -> Unit) {
        scope.launch {
            val text = getOrCreateCore()?.copyQueueTracklist().orEmpty()
            if (text.isNotEmpty()) {
                withContext(Dispatchers.Main) { onReady(text) }
            }
        }
    }

    // --- M3 Synced Lyrics, Video Clip, EQ / AutoEq / APO & Theme Studio ---

    fun loadLyricsForCurrent() {
        val track = _uiState.value.activeDisplayTrack() ?: return
        _uiState.update {
            it.copy(
                lyricsState = FfiLyricsState(
                    trackId = track.id,
                    lines = emptyList(),
                    sourceName = "",
                    isSynced = false,
                    offsetMs = 0L,
                    isLoading = true,
                ),
            )
        }
        scope.launch { getOrCreateCore()?.loadLyrics(track) }
    }

    fun nudgeLyricsOffsetMs(deltaMs: Long) {
        scope.launch { getOrCreateCore()?.nudgeLyricsOffsetMs(deltaMs) }
    }

    fun resolveVideoForCurrent() {
        val track = _uiState.value.activeDisplayTrack() ?: return
        _uiState.update {
            it.copy(
                videoStreams = FfiVideoStreamsState(
                    trackId = track.id,
                    videoId = track.youtubeVideoId.orEmpty(),
                    isOfficialMv = false,
                    options = emptyList(),
                    isLoading = true,
                ),
            )
        }
        scope.launch { getOrCreateCore()?.resolveVideoStreams(track) }
    }

    fun updateEq(eq: FfiEqConfig) {
        _uiState.update { it.copy(eqConfig = eq) }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.setEq(eq) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun applyEqPreset(name: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.applyEqPreset(name) }
                .onSuccess { cfg -> _uiState.update { it.copy(eqConfig = cfg) } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun searchAutoEq(query: String) {
        replaceJob(
            autoEqSearchJob,
            scope.launch {
                val handle = getOrCreateCore() ?: return@launch
                val matches = handle.searchAutoeq(query)
                _uiState.update { it.copy(autoEqProfiles = matches) }
            },
        )
    }

    fun applyAutoEqProfile(profileName: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.applyAutoeqProfile(profileName) }
                .onSuccess { cfg -> _uiState.update { it.copy(eqConfig = cfg) } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun importEqApo(apoText: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.importEqApo(apoText) }
                .onSuccess { cfg -> _uiState.update { it.copy(eqConfig = cfg) } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun exportEqApo(onReady: (String) -> Unit) {
        scope.launch {
            val text = getOrCreateCore()?.exportEqApo().orEmpty()
            if (text.isNotEmpty()) {
                withContext(Dispatchers.Main) { onReady(text) }
            }
        }
    }

    fun updateDsp(dsp: FfiDspSettings) {
        _uiState.update { it.copy(dspSettings = dsp) }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.setDsp(dsp) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun previewTheme(theme: FfiThemeConfig) {
        _uiState.update { it.copy(themeConfig = theme) }
    }

    fun updateTheme(theme: FfiThemeConfig) {
        _uiState.update { it.copy(themeConfig = theme) }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.setTheme(theme) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun applyThemePreset(name: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.applyThemePreset(name) }
                .onSuccess { cfg -> _uiState.update { it.copy(themeConfig = cfg) } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun exportThemeJson(onReady: (String) -> Unit) {
        scope.launch {
            val json = runCatching { getOrCreateCore()?.exportThemeJson() }.getOrNull().orEmpty()
            if (json.isNotEmpty()) {
                withContext(Dispatchers.Main) { onReady(json) }
            }
        }
    }

    fun importThemeJson(rawJson: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.importThemeJson(rawJson) }
                .onSuccess { cfg -> _uiState.update { it.copy(themeConfig = cfg) } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    // --- Home & Search ---

    fun loadHome(forceRefresh: Boolean, moodIdx: Int? = null) {
        scope.launch { getOrCreateCore()?.loadHome(forceRefresh, moodIdx?.toUInt()) }
    }

    fun loadHomeMore() {
        val snap = _uiState.value.homeState
        if (snap.isLoading || snap.isLoadingMore) return
        scope.launch { getOrCreateCore()?.loadHomeMore() }
    }

    private val detailOpenSeq = AtomicLong(0L)
    private val expectedAsyncDetailSeq = AtomicLong(0L)
    private val expectedAsyncDetailId = AtomicReference<String?>(null)

    fun openStation(stationId: String) {
        val seq = detailOpenSeq.incrementAndGet()
        expectedAsyncDetailSeq.set(seq)
        expectedAsyncDetailId.set(stationId.trim())
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            if (detailOpenSeq.get() != seq) return@launch
            _uiState.update { it.copy(statusMessage = "Loading station...") }
            runCatching { handle.openStation(stationId) }
                .onFailure { err ->
                    if (detailOpenSeq.get() == seq) {
                        expectedAsyncDetailSeq.set(0L)
                        expectedAsyncDetailId.set(null)
                        _uiState.update {
                            it.copy(
                                statusMessage = err.message,
                                detailLoadFailureCount = it.detailLoadFailureCount + 1L,
                            )
                        }
                    }
                }
        }
    }

    fun openBrowseDetail(browseId: String, kind: FfiCardKind) {
        val seq = detailOpenSeq.incrementAndGet()
        expectedAsyncDetailSeq.set(seq)
        expectedAsyncDetailId.set(browseId.trim())
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            if (detailOpenSeq.get() != seq) return@launch
            _uiState.update { it.copy(statusMessage = "Loading collection...") }
            runCatching { handle.openBrowseDetail(browseId, kind) }
                .onFailure { err ->
                    if (detailOpenSeq.get() == seq) {
                        expectedAsyncDetailSeq.set(0L)
                        expectedAsyncDetailId.set(null)
                        _uiState.update {
                            it.copy(
                                statusMessage = err.message,
                                detailLoadFailureCount = it.detailLoadFailureCount + 1L,
                            )
                        }
                    }
                }
        }
    }

    fun instantSearchLocal(query: String) {
        replaceJob(
            localSearchJob,
            scope.launch {
                val handle = getOrCreateCore() ?: return@launch
                val hits = runCatching { handle.instantSearchLocal(query) }.getOrDefault(emptyList())
                _uiState.update { st ->
                    st.copy(
                        searchResults = st.searchResults.copy(
                            query = query,
                            localTracks = hits,
                        ),
                    )
                }
            },
        )
    }

    fun searchOnline(query: String) {
        replaceJob(
            onlineSearchJob,
            scope.launch {
                val handle = getOrCreateCore() ?: return@launch
                runCatching { handle.searchOnline(query) }
                    .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
            },
        )
    }

    fun clearSearchResults() {
        replaceJob(localSearchJob, null)
        replaceJob(onlineSearchJob, null)
        _uiState.update { st ->
            st.copy(
                searchResults = FfiSearchResults(
                    query = "",
                    localTracks = emptyList(),
                    onlineTracks = emptyList(),
                    onlineCards = emptyList(),
                    isLoading = false,
                ),
            )
        }
        replaceJob(
            onlineSearchJob,
            scope.launch {
                runCatchingCancelSafe { getOrCreateCore()?.searchOnline("") }
            },
        )
    }

    fun browseGenre(genre: String) {
        replaceJob(
            onlineSearchJob,
            scope.launch {
                val handle = getOrCreateCore() ?: return@launch
                runCatching { handle.browseGenre(genre) }
                    .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
            },
        )
    }

    fun clearRecentSearches() {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.clearRecentSearches() }
            _uiState.update { it.copy(recentSearches = emptyList()) }
        }
    }

    fun importPublicUrl(url: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _uiState.update { it.copy(statusMessage = "Importing URL...") }
            runCatching { handle.importPublicUrl(url) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    // --- Library, Local Lossless & Collection Detail ---

    fun setPlaylistFilter(source: FfiPlaylistSourceFilter) {
        _uiState.update { it.copy(playlistSourceFilter = source) }
        scope.launch { refreshLibraryInternal() }
    }

    fun cyclePlaylistSort() {
        val next = when (_uiState.value.playlistSort) {
            FfiPlaylistSort.NEWEST -> FfiPlaylistSort.OLDEST
            FfiPlaylistSort.OLDEST -> FfiPlaylistSort.NAME_AZ
            FfiPlaylistSort.NAME_AZ -> FfiPlaylistSort.NEWEST
        }
        _uiState.update { it.copy(playlistSort = next) }
        scope.launch { refreshLibraryInternal() }
    }

    fun openPlaylistDetail(playlistId: String, sort: FfiDetailSort = FfiDetailSort.ORIGINAL) {
        val seq = detailOpenSeq.incrementAndGet()
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.getPlaylistDetail(playlistId, sort) }
                .onSuccess { detail ->
                    if (detailOpenSeq.get() != seq) return@onSuccess
                    _uiState.update {
                        it.copy(
                            activeDetail = detail,
                            originalDetailTracks = detail.tracks,
                            detailSort = sort,
                        )
                    }
                }
                .onFailure { err ->
                    if (detailOpenSeq.get() == seq) {
                        _uiState.update {
                            it.copy(
                                statusMessage = err.message,
                                detailLoadFailureCount = it.detailLoadFailureCount + 1L,
                            )
                        }
                    }
                }
        }
    }

    fun openAlbumDetail(albumName: String, artistName: String, sort: FfiDetailSort = FfiDetailSort.ORIGINAL) {
        val seq = detailOpenSeq.incrementAndGet()
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.getAlbumDetail(albumName, artistName, sort) }
                .onSuccess { detail ->
                    if (detailOpenSeq.get() != seq) return@onSuccess
                    _uiState.update {
                        it.copy(
                            activeDetail = detail,
                            originalDetailTracks = detail.tracks,
                            detailSort = sort,
                        )
                    }
                }
                .onFailure { err ->
                    if (detailOpenSeq.get() == seq) {
                        _uiState.update { it.copy(statusMessage = err.message) }
                    }
                }
        }
    }

    fun openArtistDetail(artistName: String, sort: FfiDetailSort = FfiDetailSort.ORIGINAL) {
        val seq = detailOpenSeq.incrementAndGet()
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.getArtistDetail(artistName, sort) }
                .onSuccess { detail ->
                    if (detailOpenSeq.get() != seq) return@onSuccess
                    _uiState.update {
                        it.copy(
                            activeDetail = detail,
                            originalDetailTracks = detail.tracks,
                            detailSort = sort,
                        )
                    }
                }
                .onFailure { err ->
                    if (detailOpenSeq.get() == seq) {
                        _uiState.update { it.copy(statusMessage = err.message) }
                    }
                }
        }
    }

    fun openLikedDetail(sort: FfiDetailSort = FfiDetailSort.ORIGINAL) {
        val seq = detailOpenSeq.incrementAndGet()
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.getLikedDetail(sort) }
                .onSuccess { detail ->
                    if (detailOpenSeq.get() != seq) return@onSuccess
                    _uiState.update {
                        it.copy(
                            activeDetail = detail,
                            originalDetailTracks = detail.tracks,
                            detailSort = sort,
                        )
                    }
                }
                .onFailure { err ->
                    if (detailOpenSeq.get() == seq) {
                        _uiState.update { it.copy(statusMessage = err.message) }
                    }
                }
        }
    }

    fun openLocalCollectionDetail(title: String, subtitle: String, tracks: List<FfiTrack>) {
        detailOpenSeq.incrementAndGet()
        expectedAsyncDetailId.set(null)
        val detail = FfiCollectionDetail(
            id = "collection:${title.lowercase()}",
            title = title,
            subtitle = subtitle,
            description = "",
            kind = FfiCardKind.PLAYLIST,
            source = FfiTrackSource.LOCAL,
            thumbnailUrl = tracks.firstOrNull()?.thumbnailUrl,
            shareUrl = null,
            canSyncToAccount = false,
            isEditablePlaylist = false,
            tracks = tracks,
        )
        _uiState.update {
            it.copy(
                activeDetail = detail,
                originalDetailTracks = tracks,
                detailSort = FfiDetailSort.ORIGINAL,
            )
        }
    }

    fun closeDetail() {
        detailOpenSeq.incrementAndGet()
        expectedAsyncDetailId.set(null)
        _uiState.update { it.copy(activeDetail = null, originalDetailTracks = emptyList()) }
    }

    fun cycleDetailSort() {
        val st = _uiState.value
        val cur = st.activeDetail ?: return
        val base = st.originalDetailTracks.ifEmpty { cur.tracks }
        val next = when (st.detailSort) {
            FfiDetailSort.ORIGINAL -> FfiDetailSort.TITLE
            FfiDetailSort.TITLE -> FfiDetailSort.ARTIST
            FfiDetailSort.ARTIST -> FfiDetailSort.DURATION
            FfiDetailSort.DURATION -> FfiDetailSort.ORIGINAL
        }
        val sorted = when (next) {
            FfiDetailSort.ORIGINAL -> base
            FfiDetailSort.TITLE -> base.sortedBy { it.title.lowercase() }
            FfiDetailSort.ARTIST -> base.sortedBy { it.artist.lowercase() }
            FfiDetailSort.DURATION -> base.sortedBy { it.durationMs }
        }
        _uiState.update {
            it.copy(
                detailSort = next,
                activeDetail = cur.copy(tracks = sorted),
            )
        }
    }

    fun createPlaylist(
        name: String,
        description: String = "",
        trackIds: List<String> = emptyList(),
        initialTrack: FfiTrack? = null,
    ) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching {
                val pl = handle.createPlaylist(name, description, trackIds)
                if (initialTrack != null) {
                    handle.addTrackToPlaylist(pl.id, initialTrack)
                }
                pl
            }
                .onSuccess { pl ->
                    val msg = if (initialTrack != null) {
                        "Created \"${pl.name}\" & added \"${initialTrack.title}\""
                    } else {
                        "Created \"${pl.name}\""
                    }
                    _uiState.update { it.copy(statusMessage = msg) }
                }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun findMatchingSavedPlaylist(detail: FfiCollectionDetail): FfiPlaylist? {
        val playlists = _uiState.value.allPlaylists.ifEmpty { _uiState.value.playlists }
        if (detail.id.startsWith("sp:playlist:")) {
            val pid = detail.id.removePrefix("sp:playlist:")
            val canonical = "spotify:playlist:$pid"
            playlists.firstOrNull { it.id == canonical }?.let { return it }
        }
        if (detail.id.startsWith("social:playlist:")) {
            val pid = detail.id.removePrefix("social:playlist:")
            val canonical = "social:pl:$pid"
            playlists.firstOrNull { it.id == canonical }?.let { return it }
        }
        return null
    }

    suspend fun findMatchingSavedPlaylistSuspend(detail: FfiCollectionDetail): FfiPlaylist? {
        findMatchingSavedPlaylist(detail)?.let { return it }
        if (detail.isEditablePlaylist || detail.id == "liked" || detail.tracks.isEmpty()) {
            return null
        }
        val handle = core ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                if (detail.id.startsWith("sp:playlist:")) {
                    val canonical = "spotify:playlist:${detail.id.removePrefix("sp:playlist:")}"
                    handle.listPlaylists().firstOrNull { it.id == canonical }?.let { return@runCatching it }
                }
                if (detail.id.startsWith("social:playlist:")) {
                    val canonical = "social:pl:${detail.id.removePrefix("social:playlist:")}"
                    handle.listPlaylists().firstOrNull { it.id == canonical }?.let { return@runCatching it }
                }
                handle.findMatchingSavedPlaylist(detail.title.trim(), detail.tracks)
            }.getOrNull()
        }
    }

    fun saveCollectionAsPlaylist(detail: FfiCollectionDetail) {
        if (detail.tracks.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "No tracks ready to save yet") }
            return
        }
        val existing = findMatchingSavedPlaylist(detail)
        if (existing != null) {
            openPlaylistDetail(existing.id, _uiState.value.detailSort)
            _uiState.update {
                it.copy(statusMessage = "Already saved in Playlists — opened \"${existing.name}\"")
            }
            return
        }
        val saveKey = detail.id.ifBlank { detail.title.trim().lowercase() }
        if (!inFlightPlaylistSaves.add(saveKey)) return
        scope.launch {
            try {
                val handle = getOrCreateCore() ?: return@launch
                val existingDbMatch = runCatching {
                    handle.findMatchingSavedPlaylist(detail.title.trim(), detail.tracks)
                }.getOrNull()
                if (existingDbMatch != null) {
                    openPlaylistDetail(existingDbMatch.id, _uiState.value.detailSort)
                    _uiState.update {
                        it.copy(statusMessage = "Already saved in Playlists — opened \"${existingDbMatch.name}\"")
                    }
                    return@launch
                }
                val rawDesc = detail.description.trim().ifBlank { detail.subtitle.trim() }
                val desc = if (rawDesc.startsWith("Imported ")) "" else rawDesc
                val existingIds = runCatching { handle.listPlaylists() }
                    .getOrDefault(_uiState.value.playlists)
                    .mapTo(HashSet()) { it.id }
                runCatching {
                    handle.saveTracksAsPlaylist(
                        name = detail.title.trim().ifBlank { "Saved Playlist" },
                        description = desc,
                        thumbnailUrl = detail.thumbnailUrl,
                        tracks = detail.tracks,
                    )
                }
                    .onSuccess { pl ->
                        val alreadyExisted = pl.id in existingIds
                        if (alreadyExisted) {
                            openPlaylistDetail(pl.id, _uiState.value.detailSort)
                            _uiState.update {
                                it.copy(statusMessage = "Already saved in Playlists — opened \"${pl.name}\"")
                            }
                        } else {
                            _uiState.update {
                                it.copy(statusMessage = "Saved \"${pl.name}\" to Playlists (${pl.trackCount} songs)")
                            }
                            val acc = _uiState.value.accountStatus
                            if (pl.id.startsWith("local:pl:") && (acc.spotifyConnected || acc.youtubeConnected)) {
                                pushLocalPlaylistToCloud(pl.id)
                            }
                        }
                    }
                    .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
            } finally {
                inFlightPlaylistSaves.remove(saveKey)
            }
        }
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.renamePlaylist(playlistId, newName) }
                .onSuccess {
                    if (_uiState.value.activeDetail?.id == playlistId) {
                        openPlaylistDetail(playlistId, _uiState.value.detailSort)
                    }
                }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun deletePlaylist(playlistId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.deletePlaylist(playlistId) }
                .onSuccess {
                    if (_uiState.value.activeDetail?.id == playlistId) {
                        closeDetail()
                    }
                }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: FfiTrack) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.addTrackToPlaylist(playlistId, track) }
                .onSuccess { _uiState.update { it.copy(statusMessage = "Added \"${track.title}\" to playlist") } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.removeTrackFromPlaylist(playlistId, trackId) }
                .onSuccess {
                    if (_uiState.value.activeDetail?.id == playlistId) {
                        openPlaylistDetail(playlistId, _uiState.value.detailSort)
                    }
                }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun deduplicatePlaylist(playlistId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.deduplicatePlaylist(playlistId) }
                .onSuccess {
                    if (_uiState.value.activeDetail?.id == playlistId) {
                        openPlaylistDetail(playlistId, _uiState.value.detailSort)
                    }
                }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun pushLocalPlaylistToCloud(playlistId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _uiState.update { it.copy(statusMessage = "Syncing playlist to account...") }
            runCatching { handle.pushLocalPlaylistToCloud(playlistId) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun toggleLike(trackId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.toggleLike(trackId) }
                .onSuccess { liked ->
                    _uiState.update { st ->
                        val detail = st.activeDetail?.let { d ->
                            d.copy(
                                tracks = d.tracks.map { t ->
                                    if (t.id == trackId) t.copy(liked = liked) else t
                                },
                            )
                        }
                        val orig = st.originalDetailTracks.map { t ->
                            if (t.id == trackId) t.copy(liked = liked) else t
                        }
                        val curTrack = st.currentTrack?.let { c ->
                            if (c.id == trackId) c.copy(liked = liked) else c
                        }
                        val nextRecent = st.recentTracks.map { r ->
                            if (r.id == trackId) r.copy(liked = liked) else r
                        }
                        val nextLiked = if (liked) {
                            if (st.likedTracks.any { it.id == trackId }) {
                                st.likedTracks.map { if (it.id == trackId) it.copy(liked = true) else it }
                            } else {
                                val target = st.activeDisplayTrack()?.takeIf { it.id == trackId }
                                    ?: orig.firstOrNull { it.id == trackId }
                                    ?: nextRecent.firstOrNull { it.id == trackId }
                                if (target != null) listOf(target.copy(liked = true)) + st.likedTracks else st.likedTracks
                            }
                        } else {
                            st.likedTracks.filterNot { it.id == trackId }
                        }
                        st.copy(
                            activeDetail = detail,
                            originalDetailTracks = orig,
                            currentTrack = curTrack,
                            recentTracks = nextRecent,
                            likedTracks = nextLiked,
                        )
                    }
                    dev.livelydesk.ferric.widget.FerricWidgetPrefs.updateLastTrackLiked(appContext, trackId, liked)
                    FerricWidgetUpdater.updateAll(appContext, _uiState.value)
                }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun scanDeviceMediaStore() {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _uiState.update { it.copy(statusMessage = "Scanning local audio...") }
            val scanRes = runCatching { LocalMediaScanner.scanMediaStore(appContext) }
            val entries = scanRes.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        statusMessage = humanizeUiError(
                            err.message,
                            context = "scan device audio library",
                        ),
                    )
                }
                return@launch
            }
            if (entries.isEmpty()) {
                _uiState.update { it.copy(statusMessage = "No local audio files found in MediaStore") }
                return@launch
            }
            runCatching { handle.scanLocalEntries(entries) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun scanSafFolder(treeUri: Uri) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _uiState.update { it.copy(statusMessage = "Scanning selected music folder...") }
            val scanRes = runCatching { LocalMediaScanner.scanSafTree(appContext, treeUri) }
            val entries = scanRes.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        statusMessage = humanizeUiError(
                            err.message,
                            context = "scan selected music folder",
                        ),
                    )
                }
                return@launch
            }
            if (entries.isEmpty()) {
                _uiState.update { it.copy(statusMessage = "No supported audio files found in folder") }
                return@launch
            }
            runCatching { handle.scanLocalEntries(entries) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun importPlaylistText(name: String, rawText: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.importPlaylistText(name, rawText) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun buildTrackShareLink(track: FfiTrack, onReady: (String?) -> Unit) {
        scope.launch {
            val link = getOrCreateCore()?.trackShareLink(track)
            withContext(Dispatchers.Main) { onReady(link) }
        }
    }

    fun buildDetailShareTracklist(detail: FfiCollectionDetail, onReady: (String) -> Unit) {
        scope.launch {
            val txt = getOrCreateCore()
                ?.formatShareTracklist(detail.title, detail.shareUrl, detail.tracks)
                .orEmpty()
            if (txt.isNotEmpty()) {
                withContext(Dispatchers.Main) { onReady(txt) }
            }
        }
    }

    fun buildDetailCsv(detail: FfiCollectionDetail, onReady: (String) -> Unit) {
        scope.launch {
            val csv = getOrCreateCore()?.formatShareCsv(detail.tracks).orEmpty()
            if (csv.isNotEmpty()) {
                withContext(Dispatchers.Main) { onReady(csv) }
            }
        }
    }

    // --- Accounts ---

    fun completeSpotifyLogin(
        accessToken: String,
        cookie: String,
        triggerSync: Boolean,
        fromSilentRefresh: Boolean = false,
        expiresAtMs: Long = 0L,
    ) {
        if (!fromSilentRefresh) {
            manualSpotifyLoginGen.incrementAndGet()
            silentSpotifyRefresher.cancel()
            silentSpotifyRefresher.resetBackoff()
        }
        val myGen = spotifyLoginGen.incrementAndGet()
        val myManualGen = manualSpotifyLoginGen.get()
        val effectiveExpiresAtMs = if (expiresAtMs > System.currentTimeMillis()) {
            expiresAtMs
        } else {
            System.currentTimeMillis() + 55L * 60L * 1000L
        }
        scope.launch {
            spotifyLoginMutex.withLock {
                if (myGen != spotifyLoginGen.get()) return@withLock
                if (fromSilentRefresh && myManualGen != manualSpotifyLoginGen.get()) return@withLock
                if (cookie.isNotBlank()) {
                    cachedSpotifySpDc = cookie
                }
                val handle = getOrCreateCore() ?: return@withLock
                runCatching {
                    handle.setSpotifySession(
                        accessToken = accessToken,
                        cookie = cookie,
                        userName = "",
                        userId = "",
                        triggerSync = triggerSync,
                    )
                    runCatching { handle.setSpotifyWebExpiryMs(effectiveExpiresAtMs) }
                }.onSuccess {
                    socialPollBackoffUntilMs = 0L
                    sendCurrentPresenceNow(handle)
                    refreshSocialAll()
                }.onFailure { err ->
                    _uiState.update { it.copy(statusMessage = err.message) }
                }
            }
        }
    }

    fun maybeRefreshSpotifyProactively() {
        val acct = _uiState.value.accountStatus
        if (!acct.spotifyConnected) return
        val expMs = acct.spotifyWebExpiresAtMs
        if (expMs <= 0L) return
        val nowMs = System.currentTimeMillis()
        // Refresh silently 8 minutes before the 1-hour Spotify token expires.
        if (nowMs + 8 * 60 * 1000L >= expMs) {
            silentSpotifyRefresher.triggerRefresh()
        }
    }

    fun onAppForegrounded() {
        setAppForeground(true)
        maybeRefreshSpotifyProactively()
        startPresenceHeartbeat()
    }

    fun onAppBackgrounded() {
        setAppForeground(false)
        // Keep presence heartbeat alive while music continues playing in the background so
        // locking the screen never drops "Listening to" status after 2.5 minutes.
        if (!_uiState.value.activeDisplayIsPlaying()) {
            replaceJob(presenceHeartbeatJob, null)
        }
    }

    private fun sendCurrentPresenceNow(handle: FerricMobileCore) {
        val st = _uiState.value
        val activeTrack = st.activeDisplayTrack()
        val activePlaying = st.activeDisplayIsPlaying()
        val isOnlineNow = appForeground.get() || activePlaying
        val shareActivityPref = _socialState.value.myProfile?.profile?.shareActivity != false
        if (shareActivityPref && activeTrack != null && activePlaying) {
            runCatching {
                handle.socialUpdatePresence(
                    activeTrack,
                    true,
                    playbackProgress.value.positionMs.coerceAtLeast(0L).toULong(),
                )
            }
        } else if (isOnlineNow) {
            runCatching { handle.socialUpdateIdlePresence(true) }
        }
        if (isOnlineNow) {
            val nowSecs = System.currentTimeMillis() / 1000L
            _socialState.update { prev ->
                val me = prev.myProfile ?: return@update prev
                val prof = me.profile
                val showOnline = prof.isPublic && !prof.privateSessionActive
                if (!showOnline) return@update prev
                val shareListening = prof.shareActivity
                val patchedMe = if (shareListening && activeTrack != null && activePlaying) {
                    prof.copy(
                        isOnline = true,
                        presenceUpdatedAt = nowSecs,
                        nowPlayingActive = true,
                        nowPlayingTrackId = activeTrack.id,
                        nowPlayingTitle = activeTrack.title,
                        nowPlayingArtist = activeTrack.artist,
                        nowPlayingThumbnailUrl = activeTrack.thumbnailUrl,
                    )
                } else if (!shareListening) {
                    prof.copy(
                        isOnline = true,
                        presenceUpdatedAt = nowSecs,
                        nowPlayingActive = false,
                        nowPlayingTrackId = null,
                        nowPlayingTitle = null,
                        nowPlayingArtist = null,
                        nowPlayingThumbnailUrl = null,
                    )
                } else {
                    prof.copy(
                        isOnline = true,
                        presenceUpdatedAt = nowSecs,
                    )
                }
                fun List<FfiSocialProfileSummary>.patchSelf(): List<FfiSocialProfileSummary> =
                    if (isEmpty()) this else map { p -> if (p.isSelf) patchedMe else p }
                val patchedSel = prev.selectedProfile?.let { det ->
                    if (det.profile.isSelf) det.copy(profile = patchedMe) else det
                }
                prev.copy(
                    myProfile = me.copy(profile = patchedMe),
                    searchResults = prev.searchResults.patchSelf(),
                    selectedProfile = patchedSel,
                )
            }
        }
    }

    @Volatile
    private var lastSocialPresencePokeMs: Long = 0L

    fun pokeSocialPresenceForOpen() {
        val now = System.currentTimeMillis()
        if (now - lastSocialPresencePokeMs < 5_000L) return
        lastSocialPresencePokeMs = now
        scope.launch(Dispatchers.IO) {
            val handle = getOrCreateCore() ?: return@launch
            sendCurrentPresenceNow(handle)
        }
    }

    private fun startPresenceHeartbeat() {
        replaceJob(
            presenceHeartbeatJob,
            scope.launch {
                while (isActive) {
                    val handle = core
                    val st = _uiState.value
                    val activePlaying = st.activeDisplayIsPlaying()
                    if (!appForeground.get() && !activePlaying) {
                        break
                    }
                    if (handle != null) {
                        sendCurrentPresenceNow(handle)
                        if (appForeground.get()) {
                            maybeRefreshSpotifyProactively()
                        }
                    }
                    delay(if (activePlaying) 35_000L else 55_000L)
                }
            },
        )
    }

    fun syncSpotify() {
        scope.launch { getOrCreateCore()?.syncSpotifyAccount() }
    }

    fun logoutSpotify() {
        manualSpotifyLoginGen.incrementAndGet()
        spotifyLoginGen.incrementAndGet()
        cachedSpotifySpDc = null
        silentSpotifyRefresher.cancel()
        silentSpotifyRefresher.resetBackoff()
        _uiState.update { prev ->
            prev.copy(accountStatus = prev.accountStatus.copy(spotifyConnected = false))
        }
        scope.launch {
            spotifyLoginMutex.withLock {
                WebCookieCleaner.clearSpotifyCookies()
                runCatching { getOrCreateCore()?.logoutSpotify() }
            }
        }
    }

    fun completeYtmLogin(cookie: String, sapisid: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching {
                handle.setYtmSession(
                    cookie = cookie,
                    sapisid = sapisid,
                    visitorData = "",
                    channelName = "",
                    accountId = "",
                )
            }.onSuccess {
                socialPollBackoffUntilMs = 0L
                runCatching { handle.socialUpdateIdlePresence(true) }
                refreshSocialAll()
            }.onFailure { err ->
                _uiState.update { it.copy(statusMessage = err.message) }
            }
        }
    }

    fun syncYtm() {
        scope.launch { getOrCreateCore()?.syncYtmAccount() }
    }

    fun logoutYtm() {
        scope.launch {
            WebCookieCleaner.clearYtmCookies()
            runCatching { getOrCreateCore()?.logoutYtm() }
        }
    }

    fun syncSubsonic(url: String, username: String, password: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _uiState.update { it.copy(statusMessage = "Connecting to Subsonic...") }
            runCatching { handle.syncSubsonic(url, username, password) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun logoutSubsonic() {
        scope.launch { runCatching { getOrCreateCore()?.logoutSubsonic() } }
    }

    // --- M4 Zero-Pairing Ferric Connect ---

    fun setConnectSheetOpen(open: Boolean) {
        nsdHelper.setSheetDiscoveryBoost(open && _uiState.value.connectState.enabled)
    }

    fun currentThemeAndShade(): Pair<FfiThemeConfig?, CoverShadeColors> =
        _uiState.value.let { it.themeConfig to it.coverShade }

    fun setConnectEnabled(enabled: Boolean) {
        if (!enabled) {
            nsdHelper.shutdown()
            remoteTickerKey = ""
            replaceJob(remoteProgressJob, null)
        }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.setConnectEnabled(enabled) }
                .onFailure { err ->
                    _uiState.update { it.copy(statusMessage = err.message ?: "Connect toggle failed") }
                }
            val nextConnect = runCatching { handle.getConnectState() }.getOrNull() ?: return@launch
            _uiState.update { prev ->
                prev.copy(
                    connectState = nextConnect,
                    connectQrCode = if (enabled) prev.connectQrCode else null,
                )
            }
            if (nextConnect.enabled && nextConnect.localTcpPort.toInt() >= 1024) {
                nsdHelper.syncRegistration(
                    deviceId = nextConnect.localDeviceId,
                    deviceName = nextConnect.localDeviceName,
                    tcpPort = nextConnect.localTcpPort.toInt(),
                    roomTagsHex = nextConnect.roomTagsHex,
                )
            } else if (!nextConnect.enabled) {
                nsdHelper.shutdown()
            }
            FerricWidgetUpdater.updateAll(appContext, _uiState.value)
        }
    }

    fun switchConnectSpeaker(targetDeviceId: String) {
        scope.launch {
            getOrCreateCore()?.connectSwitchSpeaker(targetDeviceId)
        }
    }

    fun setConnectVolume(targetDeviceId: String, volumeNorm: Float, persist: Boolean = true) {
        val clamped = volumeNorm.coerceIn(0f, 1.5f)
        val isLocalTarget = targetDeviceId == _uiState.value.connectState.localDeviceId || targetDeviceId.isEmpty()
        if (isLocalTarget) {
            _uiState.update { it.copy(localVolume = clamped) }
            if (persist) {
                appContext.getSharedPreferences("ferric_device", Context.MODE_PRIVATE)
                    .edit()
                    .putFloat("user_local_volume", clamped)
                    .apply()
            }
        } else {
            // Optimistically mirror remote peer volume in UI state so sliders never bounce back
            // to the stale pre-ACK value while the LAN/cloud volume packet is in flight.
            _uiState.update { st ->
                st.copy(
                    connectState = st.connectState.copy(
                        peers = st.connectState.peers.map { peer ->
                            if (peer.deviceId == targetDeviceId) peer.copy(volumeNorm = clamped) else peer
                        },
                    ),
                )
            }
        }
        pendingConnectVol = targetDeviceId to clamped
        if (connectVolumeRunning.compareAndSet(false, true)) {
            connectVolumeJob.set(
                scope.launch(playbackControlDispatcher) {
                    try {
                        val handle = getOrCreateCore() ?: return@launch
                        while (true) {
                            val next = pendingConnectVol
                            if (next == null) {
                                connectVolumeRunning.set(false)
                                if (pendingConnectVol == null || !connectVolumeRunning.compareAndSet(false, true)) {
                                    break
                                }
                                continue
                            }
                            pendingConnectVol = null
                            runCatching { handle.connectSetRemoteVolume(next.first, next.second) }
                            if (pendingConnectVol != null) {
                                delay(16L)
                            }
                        }
                    } finally {
                        connectVolumeRunning.set(false)
                    }
                },
            )
        }
    }

    fun loadConnectQrCode(regenerate: Boolean) {
        scope.launch {
            val qr = getOrCreateCore()?.connectGetQrCode(regenerate) ?: return@launch
            _uiState.update { it.copy(connectQrCode = qr) }
        }
    }

    fun pairConnectQrUri(uri: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            if (!handle.isConnectEnabled()) {
                runCatching { handle.setConnectEnabled(true) }
                val nextConnect = runCatching { handle.getConnectState() }.getOrNull()
                if (nextConnect != null) {
                    _uiState.update { it.copy(connectState = nextConnect) }
                    if (nextConnect.enabled && nextConnect.localTcpPort.toInt() >= 1024) {
                        nsdHelper.syncRegistration(
                            deviceId = nextConnect.localDeviceId,
                            deviceName = nextConnect.localDeviceName,
                            tcpPort = nextConnect.localTcpPort.toInt(),
                            roomTagsHex = nextConnect.roomTagsHex,
                        )
                    }
                }
            }
            runCatching { handle.connectPairQr(uri) }
        }
    }

    fun approveConnectPeer(deviceId: String) {
        scope.launch {
            getOrCreateCore()?.connectApprovePeer(deviceId)
        }
    }

    fun denyConnectPeer(deviceId: String) {
        scope.launch {
            getOrCreateCore()?.connectDenyPeer(deviceId)
        }
    }

    fun revokeTrustedDevice(deviceId: String) {
        scope.launch {
            getOrCreateCore()?.connectRevokeTrustedDevice(deviceId)
        }
    }

    // --- M5 Offline Downloads, Storage & Listening Stats ---

    fun downloadTrackOffline(track: FfiTrack) {
        scope.launch {
            _uiState.update { it.copy(statusMessage = "Downloading '${track.title}'...") }
            getOrCreateCore()?.downloadTrack(track)
        }
    }

    fun downloadTracksOffline(tracks: List<FfiTrack>) {
        if (tracks.isEmpty()) return
        scope.launch {
            _uiState.update { it.copy(statusMessage = "Downloading ${tracks.size} track(s) for offline playback...") }
            runCatching { getOrCreateCore()?.downloadTracks(tracks) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun downloadPlaylistOffline(playlistId: String) {
        scope.launch {
            _uiState.update { it.copy(statusMessage = "Downloading playlist for offline playback...") }
            runCatching { getOrCreateCore()?.downloadPlaylist(playlistId) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun deleteOfflineTrack(trackId: String) {
        scope.launch {
            runCatching { getOrCreateCore()?.deleteOfflineTrack(trackId) }
            refreshStorageAndStats()
        }
    }

    fun deleteAllOfflineDownloads() {
        scope.launch {
            runCatching { getOrCreateCore()?.deleteAllOfflineDownloads() }
            refreshStorageAndStats()
        }
    }

    fun clearAudioCache() {
        scope.launch {
            getOrCreateCore()?.clearAudioCache()
            refreshStorageAndStats()
        }
    }

    fun clearArtworkCache() {
        scope.launch {
            getOrCreateCore()?.clearArtworkCache()
            runCatching {
                val loader = SingletonImageLoader.get(appContext)
                loader.memoryCache?.clear()
                loader.diskCache?.clear()
            }
            refreshStorageAndStats()
        }
    }

    fun dismissStreakCelebration() {
        _uiState.update {
            it.copy(
                streakCelebrationDays = 0,
                streakCelebrationPrevDays = 0,
                streakCelebrationIsPreview = false,
            )
        }
    }

    fun celebrateUnlockedStreak(days: Int) {
        val st = _uiState.value.listeningStats
        val maxEarned = maxOf(st?.currentStreakDays?.toInt() ?: 0, st?.longestStreakDays?.toInt() ?: 0)
        if (days <= 0 || days > maxEarned) {
            notifyLockedStreakMilestone(days.coerceAtLeast(1))
            return
        }
        _uiState.update {
            it.copy(
                streakCelebrationDays = days,
                streakCelebrationPrevDays = (days - 1).coerceAtLeast(0),
                streakCelebrationIsPreview = false,
            )
        }
    }

    fun notifyLockedStreakMilestone(days: Int) {
        postToast("Locked · Listen to music for $days consecutive days to reveal this mystery flame!")
    }

    private fun syncStreakAndWidgets(streakDays: Int, allowCelebration: Boolean = false) {
        val streakPrefs = appContext.getSharedPreferences("ferric_streak", Context.MODE_PRIVATE)
        if (streakDays > 0) {
            dev.livelydesk.ferric.widget.FerricWidgetPrefs.saveLastKnownStreak(appContext, streakDays)
            val prevKnown = streakPrefs.getInt("last_known_streak", -1)
            var lastCelebratedDay = streakPrefs.getInt("last_celebrated_streak", 0)
            val tzOffMs = TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()
            val todayBucket = (System.currentTimeMillis() + tzOffMs) / 86_400_000L
            if (streakDays < lastCelebratedDay) {
                lastCelebratedDay = if (allowCelebration && streakDays == 1) 0 else streakDays
                streakPrefs.edit().putInt("last_celebrated_streak", lastCelebratedDay).apply()
            }
            // Auto-celebrate strictly on milestone days (1, 10, 50, 100, 500, 1000) rather than
            // popping up every single day; users can still tap the flame badge anytime to view.
            val isMilestone = streakDays in setOf(1, 10, 50, 100, 500, 1000)
            if (allowCelebration && isMilestone && streakDays > lastCelebratedDay) {
                streakPrefs.edit()
                    .putInt("last_known_streak", streakDays)
                    .putInt("last_celebrated_streak", streakDays)
                    .putLong("last_celebrated_bucket", todayBucket)
                    .apply()
                _uiState.update {
                    it.copy(
                        streakCelebrationDays = streakDays,
                        streakCelebrationPrevDays = prevKnown.coerceIn(0, (streakDays - 1).coerceAtLeast(0)),
                        streakCelebrationIsPreview = false,
                    )
                }
            } else {
                val needKnown = prevKnown < 0 || streakDays != prevKnown
                val needSilentMark = (streakDays > lastCelebratedDay && !isMilestone) ||
                    (lastCelebratedDay == 0 && !allowCelebration)
                if (needKnown || needSilentMark) {
                    streakPrefs.edit().apply {
                        if (needKnown) putInt("last_known_streak", streakDays)
                        if (needSilentMark) putInt("last_celebrated_streak", streakDays)
                    }.apply()
                }
            }
        } else {
            val needResetKnown = streakPrefs.getInt("last_known_streak", -1) != 0
            val needResetCel = streakPrefs.getInt("last_celebrated_streak", 0) != 0
            if (needResetKnown || needResetCel) {
                streakPrefs.edit()
                    .putInt("last_known_streak", 0)
                    .putInt("last_celebrated_streak", 0)
                    .apply()
            }
        }
        FerricWidgetUpdater.updateAll(appContext, _uiState.value)
    }

    fun refreshStorageAndStats(allowCelebration: Boolean = false) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            val storage = runCatching { handle.getStorageStats() }.getOrNull()
            val tzOffsetSecs = (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L)
            val stats = runCatching { handle.getListeningStats(tzOffsetSecs) }.getOrNull()
            _uiState.update {
                it.copy(
                    storageStats = storage ?: it.storageStats,
                    listeningStats = stats ?: it.listeningStats,
                )
            }
            if (stats != null) {
                syncStreakAndWidgets(stats.currentStreakDays.toInt(), allowCelebration = allowCelebration)
            }
        }
    }

    fun loadAnnualRecap(year: Int) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            val tzOffsetSecs = (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L)
            val recap = runCatching { handle.getAnnualRecap(year, tzOffsetSecs) }.getOrNull()
            _uiState.update { it.copy(annualRecap = recap) }
        }
    }

    fun createRecapTopPlaylist(year: Int) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            val tzOffsetSecs = (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L)
            runCatching { handle.createRecapTopPlaylist(year, tzOffsetSecs) }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun requestHistorySync() {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.requestHistorySync() }
            postToast("Syncing listening history with paired devices...")
        }
    }

    fun exportPlayHistoryBackupJson(onReady: (String) -> Unit) {
        scope.launch {
            val json = runCatching { getOrCreateCore()?.exportPlayHistoryBackupJson() }.getOrNull()?.trim().orEmpty()
            if (json.isNotEmpty() && json != "[]") {
                withContext(Dispatchers.Main) { onReady(json) }
            } else {
                postToast("No listening history to back up yet")
            }
        }
    }

    fun importPlayHistoryBackupJson(rawJson: String, yearToReload: Int) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.importPlayHistoryBackupJson(rawJson) }
                .onSuccess {
                    refreshStorageAndStats()
                    loadAnnualRecap(yearToReload)
                }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message) } }
        }
    }

    fun postToast(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun refreshOutputRoute() {
        val label = OutputRouteHelper.activeOutputLabel(appContext)
        _uiState.update { it.copy(activeOutputRoute = label) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun onTrimMemory() {
        _trimMemoryTick.update { it + 1 }
        scope.launch(Dispatchers.IO) { core?.trimMemory() }
    }

    private fun triggerStartupUpdateCheckIfEnabled(handle: FerricMobileCore) {
        if (!startupUpdateChecked.compareAndSet(false, true)) return
        val prefs = appContext.getSharedPreferences(PREFS_DEVICE, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(PREF_AUTO_CHECK_UPDATES, true)) return
        val localVersion = InAppApkInstaller.normalizeAppVersion(BuildConfig.VERSION_NAME)
        scope.launch {
            val found = runCatchingCancelSafe {
                handle.checkLatestRelease(localVersion)
            }.getOrNull() ?: return@launch
            val outcome = UpdateCheckOutcome(
                hasUpdate = true,
                tag = found.tag,
                releaseUrl = found.releaseUrl,
                summary = found.summary.ifBlank { "New Ferric release ${found.tag} is available." },
            )
            val popup = UpdatePopupPolicy.resolveStartupPopup(
                outcome = outcome,
                autoCheckEnabled = prefs.getBoolean(PREF_AUTO_CHECK_UPDATES, true),
                skippedTag = prefs.getString(PREF_SKIPPED_UPDATE_TAG, null),
            )
            _uiState.update {
                it.copy(
                    availableUpdate = outcome,
                    startupUpdatePopup = popup ?: it.startupUpdatePopup,
                )
            }
        }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        appContext.getSharedPreferences(PREFS_DEVICE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_AUTO_CHECK_UPDATES, enabled)
            .apply()
        _uiState.update {
            it.copy(
                autoCheckUpdates = enabled,
                startupUpdatePopup = if (enabled) it.startupUpdatePopup else null,
            )
        }
    }

    fun dismissStartupUpdatePopup() {
        _uiState.update { it.copy(startupUpdatePopup = null) }
    }

    fun skipUpdateVersion(tag: String) {
        val cleanTag = tag.trim()
        if (cleanTag.isNotEmpty()) {
            appContext.getSharedPreferences(PREFS_DEVICE, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_SKIPPED_UPDATE_TAG, cleanTag)
                .apply()
        }
        _uiState.update { it.copy(startupUpdatePopup = null) }
    }

    fun checkForUpdates(onResult: (UpdateCheckOutcome) -> Unit) {
        val localVersion = InAppApkInstaller.normalizeAppVersion(BuildConfig.VERSION_NAME)
        scope.launch {
            val outcome = runCatchingCancelSafe {
                val handle = getOrCreateCore()
                    ?: error("Core runtime unavailable")
                val found = handle.checkLatestRelease(localVersion)
                if (found != null) {
                    appContext.getSharedPreferences(PREFS_DEVICE, Context.MODE_PRIVATE)
                        .edit()
                        .remove(PREF_SKIPPED_UPDATE_TAG)
                        .apply()
                    UpdateCheckOutcome(
                        hasUpdate = true,
                        tag = found.tag,
                        releaseUrl = found.releaseUrl,
                        summary = found.summary.ifBlank { "New Ferric release ${found.tag} is available." },
                    )
                } else {
                    UpdateCheckOutcome(
                        upToDate = true,
                        summary = "You are on the latest Ferric release (v$localVersion).",
                    )
                }
            }.getOrElse { err ->
                UpdateCheckOutcome(
                    error = humanizeUiError(err.message, context = "check for updates"),
                )
            }
            if (outcome.hasUpdate || outcome.upToDate) {
                _uiState.update {
                    it.copy(
                        availableUpdate = if (outcome.hasUpdate) outcome else null,
                    )
                }
            }
            withContext(Dispatchers.Main) {
                onResult(outcome)
            }
        }
    }

    fun startInAppUpdate(tag: String) {
        val cleanTag = tag.trim()
        if (cleanTag.isEmpty()) {
            _uiState.update {
                it.copy(updateInstallState = ApkInstallStatus.Failed(tag, "Missing update tag"))
            }
            return
        }
        val current = _uiState.value.updateInstallState
        if (current is ApkInstallStatus.Downloading && current.tag == cleanTag) {
            return
        }
        if (current is ApkInstallStatus.ReadyToInstall && current.tag == cleanTag && File(current.apkPath).isFile) {
            _uiState.update { it.copy(updateInstallState = ApkInstallStatus.ReadyToInstall(cleanTag, current.apkPath)) }
            return
        }
        replaceJob(updateDownloadJob, null)
        core?.cancelAndroidUpdateDownload()
        val gen = lifecycleGen.get()
        val localVersion = InAppApkInstaller.normalizeAppVersion(BuildConfig.VERSION_NAME)
        val abis = Build.SUPPORTED_ABIS.toList()
        _uiState.update {
            it.copy(updateInstallState = ApkInstallStatus.Downloading(tag = cleanTag, percent = null))
        }
        replaceJob(
            updateDownloadJob,
            scope.launch {
                val result = runCatchingCancelSafe {
                    val handle = getOrCreateCore()
                        ?: error("Core runtime unavailable")
                    handle.downloadAndroidUpdate(cleanTag, localVersion, abis)
                }
                if (gen != lifecycleGen.get()) return@launch
                result.onSuccess { apkPath ->
                    _uiState.update {
                        it.copy(updateInstallState = ApkInstallStatus.ReadyToInstall(cleanTag, apkPath))
                    }
                }.onFailure { err ->
                    val msg = humanizeUiError(err.message, context = "download update")
                    _uiState.update {
                        it.copy(
                            updateInstallState = ApkInstallStatus.Failed(cleanTag, msg),
                            statusMessage = msg,
                        )
                    }
                }
            },
        )
    }

    fun cancelInAppUpdate() {
        replaceJob(updateDownloadJob, null)
        core?.cancelAndroidUpdateDownload()
        _uiState.update { it.copy(updateInstallState = ApkInstallStatus.Idle) }
    }

    // --- Ferric Social Native (Supabase) & Spotify-Native Social ---

    private val socialPresencePollInFlight = AtomicBoolean(false)
    private val socialMessagesPollInFlight = AtomicBoolean(false)
    private val socialRefreshGen = AtomicLong(0L)
    private val socialProfileUpdateGen = AtomicLong(0L)
    private val socialProfileUpdateInFlight = AtomicInteger(0)
    private val socialNonQuickProfileLoads = AtomicInteger(0)
    private val socialProfileMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile
    private var lastConfirmedSocialProfile: FfiSocialProfileSummary? = null
    private val socialThreadSeq = AtomicLong(0L)
    private val socialThreadLoadSeq = AtomicLong(0L)
    private val socialInboxSeq = AtomicLong(0L)
    @Volatile
    private var socialPollBackoffUntilMs: Long = 0L
    @Volatile
    private var lastSocialFullRefreshAtMs: Long = 0L

    private fun applyOptimisticSelfPresence(profile: FfiSocialProfileSummary): FfiSocialProfileSummary {
        val showOnline = profile.isPublic && !profile.privateSessionActive
        if (!showOnline) return profile
        val st = _uiState.value
        val activeTrack = st.activeDisplayTrack()
        val activePlaying = st.activeDisplayIsPlaying()
        val isOnlineNow = appForeground.get() || activePlaying
        if (!isOnlineNow) return profile
        val nowSecs = System.currentTimeMillis() / 1000L
        return if (profile.shareActivity && activeTrack != null && activePlaying) {
            profile.copy(
                isOnline = true,
                presenceUpdatedAt = maxOf(profile.presenceUpdatedAt, nowSecs),
                nowPlayingActive = true,
                nowPlayingTrackId = activeTrack.id,
                nowPlayingTitle = activeTrack.title,
                nowPlayingArtist = activeTrack.artist,
                nowPlayingThumbnailUrl = activeTrack.thumbnailUrl,
            )
        } else if (!profile.shareActivity) {
            if (!profile.isOnline || profile.nowPlayingActive) {
                profile.copy(
                    isOnline = true,
                    presenceUpdatedAt = maxOf(profile.presenceUpdatedAt, nowSecs),
                    nowPlayingActive = false,
                    nowPlayingTrackId = null,
                    nowPlayingTitle = null,
                    nowPlayingArtist = null,
                    nowPlayingThumbnailUrl = null,
                )
            } else {
                profile
            }
        } else if (!profile.isOnline) {
            profile.copy(
                isOnline = true,
                presenceUpdatedAt = maxOf(profile.presenceUpdatedAt, nowSecs),
            )
        } else {
            profile
        }
    }

    fun refreshSocialAll() {
        val gen = socialRefreshGen.incrementAndGet()
        val profileGenAtStart = socialProfileUpdateGen.get()
        lastSocialFullRefreshAtMs = System.currentTimeMillis()
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            val meRes = runCatching { handle.socialMe() }
            val me = meRes.getOrNull()
            val authErr = if (me == null) meRes.exceptionOrNull()?.message else null
            if (me == null) {
                val msg = authErr.orEmpty()
                if (socialRefreshGen.get() == gen) {
                    if (msg.contains("401") || msg.contains("429")) {
                        socialPollBackoffUntilMs = System.currentTimeMillis() + 60_000L
                    }
                    _socialState.update { prev ->
                        prev.copy(
                            isLoading = socialNonQuickProfileLoads.get() > 0,
                            authError = authErr ?: prev.authError,
                        )
                    }
                }
                return@launch
            }
            if (socialRefreshGen.get() != gen) return@launch
            socialPollBackoffUntilMs = 0L
            val prevState = _socialState.value
            val threadSeq = socialThreadSeq.incrementAndGet()
            val inboxSeq = socialInboxSeq.incrementAndGet()
            val (feed, inbox, friends, followers, following, people, refreshedThread, refreshedJam, refreshedProfile) = coroutineScope {
                val feedDef = async { runCatching { handle.socialFeed() }.getOrNull() }
                val inboxDef = async { runCatching { handle.socialInbox() }.getOrNull() }
                val friendsDef = async { runCatching { handle.socialListFriends(null) }.getOrNull() }
                val followersDef = async { runCatching { handle.socialListFollows(null, true) }.getOrNull() }
                val followingDef = async { runCatching { handle.socialListFollows(null, false) }.getOrNull() }
                val peopleDef = async {
                    runCatching { handle.socialSearchProfiles(prevState.searchQuery.trim()) }.getOrNull()
                }
                val threadDef = async {
                    when {
                        !prevState.activeGroupId.isNullOrBlank() ->
                            runCatching { handle.socialThreadMessages(null, prevState.activeGroupId, true) }.getOrNull()
                        !prevState.activePeerHandle.isNullOrBlank() ->
                            runCatching { handle.socialThreadMessages(prevState.activePeerHandle, null, true) }.getOrNull()
                        else -> null
                    }
                }
                val jamCode = prevState.activeJam?.roomCode
                val jamDef = async {
                    if (!jamCode.isNullOrBlank()) {
                        runCatching { handle.socialJamState(jamCode) }.getOrNull()
                    } else {
                        null
                    }
                }
                val selectedHandle = prevState.selectedProfile?.profile?.handle
                val profileDef = async {
                    if (!selectedHandle.isNullOrBlank()) {
                        runCatching { handle.socialGetProfile(selectedHandle) }.getOrNull()
                    } else {
                        null
                    }
                }
                SocialRefreshTuple(
                    feed = feedDef.await(),
                    inbox = inboxDef.await(),
                    friends = friendsDef.await(),
                    followers = followersDef.await(),
                    following = followingDef.await(),
                    people = peopleDef.await(),
                    thread = threadDef.await(),
                    jam = jamDef.await(),
                    selectedProfile = profileDef.await(),
                )
            }
            if (socialRefreshGen.get() != gen) return@launch
            _socialState.update { prev ->
                val keepLocalPrivacy = socialProfileUpdateInFlight.get() > 0 ||
                    socialProfileUpdateGen.get() != profileGenAtStart
                if (!keepLocalPrivacy) {
                    lastConfirmedSocialProfile = me.profile
                }
                val mergedMe = if (keepLocalPrivacy && prev.myProfile != null) {
                    val lp = prev.myProfile.profile
                    me.copy(
                        profile = lp.copy(
                            followersCount = me.profile.followersCount,
                            followingCount = me.profile.followingCount,
                        ),
                    )
                } else {
                    me.copy(profile = applyOptimisticSelfPresence(me.profile))
                }
                val selfProfile = mergedMe.profile
                fun List<FfiSocialProfileSummary>.patchSelfSummary(): List<FfiSocialProfileSummary> =
                    if (isEmpty()) this else map { p -> if (p.isSelf) selfProfile else p }
                val sameThread = prev.activeGroupId == prevState.activeGroupId &&
                    prev.activePeerHandle == prevState.activePeerHandle
                val sameSelected = refreshedProfile != null &&
                    prev.selectedProfile?.profile?.handle.equals(
                        refreshedProfile.profile.handle,
                        ignoreCase = true,
                    )
                val nextSelectedRaw = if (sameSelected) refreshedProfile else prev.selectedProfile
                val nextSelected = nextSelectedRaw?.let { det ->
                    if (det.profile.isSelf) det.copy(profile = selfProfile) else det
                }
                prev.copy(
                    isLoading = socialNonQuickProfileLoads.get() > 0,
                    myProfile = mergedMe,
                    feed = feed ?: prev.feed,
                    inbox = if (socialInboxSeq.get() == inboxSeq) (inbox ?: prev.inbox) else prev.inbox,
                    friends = (friends ?: prev.friends).patchSelfSummary(),
                    myFollowers = (followers ?: prev.myFollowers).patchSelfSummary(),
                    myFollowing = (following ?: prev.myFollowing).patchSelfSummary(),
                    activeThread = if (sameThread && socialThreadSeq.get() == threadSeq) {
                        refreshedThread ?: prev.activeThread
                    } else {
                        prev.activeThread
                    },
                    searchResults = (people ?: prev.searchResults).patchSelfSummary(),
                    selectedProfile = nextSelected,
                    activeJam = refreshedJam ?: prev.activeJam,
                    authError = null,
                )
            }
        }
    }

    fun ensureSocialPeopleListsLoaded() {
        val snap = _socialState.value
        if (snap.friends.isNotEmpty() || snap.myFollowers.isNotEmpty() || snap.myFollowing.isNotEmpty()) {
            return
        }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            val (friends, followers, following) = coroutineScope {
                val f1 = async { runCatching { handle.socialListFriends(null) }.getOrNull() }
                val f2 = async { runCatching { handle.socialListFollows(null, true) }.getOrNull() }
                val f3 = async { runCatching { handle.socialListFollows(null, false) }.getOrNull() }
                Triple(f1.await(), f2.await(), f3.await())
            }
            _socialState.update { prev ->
                prev.copy(
                    friends = friends ?: prev.friends,
                    myFollowers = followers ?: prev.myFollowers,
                    myFollowing = following ?: prev.myFollowing,
                )
            }
        }
    }

    private data class SocialRefreshTuple(
        val feed: List<FfiSocialFeedItem>?,
        val inbox: FfiSocialInboxBundle?,
        val friends: List<FfiSocialProfileSummary>?,
        val followers: List<FfiSocialProfileSummary>?,
        val following: List<FfiSocialProfileSummary>?,
        val people: List<FfiSocialProfileSummary>?,
        val thread: FfiSocialThreadBundle?,
        val jam: FfiSocialJamRoom?,
        val selectedProfile: FfiSocialProfileDetail?,
    )

    private data class PresencePollOutcome(
        val feed: Result<List<FfiSocialFeedItem>>? = null,
        val friends: Result<List<FfiSocialProfileSummary>>? = null,
        val followers: Result<List<FfiSocialProfileSummary>>? = null,
        val following: Result<List<FfiSocialProfileSummary>>? = null,
        val followList: Result<List<FfiSocialProfileSummary>>? = null,
        val people: Result<List<FfiSocialProfileSummary>>? = null,
        val detail: Result<FfiSocialProfileDetail>? = null,
    )

    fun refreshSocialLivePresenceSilent(tabKey: String, isInitialEntry: Boolean = false) {
        if (!appForeground.get()) return
        if (_socialState.value.authError != null) return
        val now = System.currentTimeMillis()
        if (now < socialPollBackoffUntilMs) return
        if (isInitialEntry && now - lastSocialFullRefreshAtMs < 5_000L) return
        if (!socialPresencePollInFlight.compareAndSet(false, true)) return
        scope.launch {
            val profileGenAtStart = socialProfileUpdateGen.get()
            try {
                val handle = getOrCreateCore() ?: return@launch
                val snap = _socialState.value
                val outcome = coroutineScope {
                    when (tabKey) {
                        "activity" -> PresencePollOutcome(
                            feed = runCatching { handle.socialFeed() },
                        )
                        "friends" -> {
                            val activeKind = if (snap.followListFromDiscover) null else snap.followListKind
                            when (activeKind) {
                                "sp_followers", "sp_following" -> PresencePollOutcome()
                                "followers" -> PresencePollOutcome(
                                    followers = runCatching { handle.socialListFollows(null, true) },
                                )
                                "following" -> PresencePollOutcome(
                                    following = runCatching { handle.socialListFollows(null, false) },
                                )
                                else -> PresencePollOutcome(
                                    friends = runCatching { handle.socialListFriends(null) },
                                )
                            }
                        }
                        "discover" -> {
                            if (snap.spotifyProfile != null || snap.spotifySearchActive) {
                                PresencePollOutcome()
                            } else if (snap.followListFromDiscover &&
                                snap.followListTitle != null &&
                                snap.followListKind != null &&
                                snap.followListKind != "sp_followers" &&
                                snap.followListKind != "sp_following"
                            ) {
                                val targetH = snap.followListTargetHandle
                                val flRes = when (snap.followListKind) {
                                    "friends" -> runCatching { handle.socialListFriends(targetH) }
                                    "followers" -> runCatching { handle.socialListFollows(targetH, true) }
                                    "following" -> runCatching { handle.socialListFollows(targetH, false) }
                                    else -> null
                                }
                                PresencePollOutcome(followList = flRes)
                            } else {
                                val peopleDef = async {
                                    runCatching { handle.socialSearchProfiles(snap.searchQuery.trim()) }
                                }
                                val selHandle = snap.selectedProfile?.profile?.handle
                                val detailDef = async {
                                    if (!selHandle.isNullOrBlank()) {
                                        runCatching { handle.socialGetProfile(selHandle) }
                                    } else {
                                        null
                                    }
                                }
                                PresencePollOutcome(
                                    people = peopleDef.await(),
                                    detail = detailDef.await(),
                                )
                            }
                        }
                        else -> PresencePollOutcome()
                    }
                }
                val attempted = listOfNotNull(
                    outcome.feed,
                    outcome.friends,
                    outcome.followers,
                    outcome.following,
                    outcome.followList,
                    outcome.people,
                    outcome.detail,
                )
                if (attempted.isEmpty()) return@launch
                val hitAuthOrRate = attempted.any { r ->
                    val msg = r.exceptionOrNull()?.message.orEmpty()
                    msg.contains("401") || msg.contains("429")
                }
                if (hitAuthOrRate) {
                    socialPollBackoffUntilMs = System.currentTimeMillis() + 60_000L
                } else if (attempted.all { it.isFailure }) {
                    socialPollBackoffUntilMs = System.currentTimeMillis() + 30_000L
                }

                val freshFeed = outcome.feed?.getOrNull()
                val freshFriends = outcome.friends?.getOrNull()
                val freshFollowers = outcome.followers?.getOrNull()
                val freshFollowing = outcome.following?.getOrNull()
                val freshFollowList = outcome.followList?.getOrNull()
                val freshPeople = outcome.people?.getOrNull()
                val freshDetail = outcome.detail?.getOrNull()

                _socialState.update { prev ->
                    val sameQuery = prev.searchQuery.trim() == snap.searchQuery.trim()
                    val sameSelected = freshDetail != null &&
                        prev.selectedProfile?.profile?.handle.equals(
                            freshDetail.profile.handle,
                            ignoreCase = true,
                        )
                    val sameFollowList = freshFollowList != null &&
                        prev.followListFromDiscover == snap.followListFromDiscover &&
                        prev.followListKind == snap.followListKind &&
                        prev.followListTargetHandle == snap.followListTargetHandle
                    val freshByHandle = buildMap {
                        freshFriends?.forEach { put(it.handle.lowercase(), it) }
                        freshFollowers?.forEach { put(it.handle.lowercase(), it) }
                        freshFollowing?.forEach { put(it.handle.lowercase(), it) }
                        freshFollowList?.forEach { put(it.handle.lowercase(), it) }
                        freshPeople?.forEach { put(it.handle.lowercase(), it) }
                        freshDetail?.profile?.let { put(it.handle.lowercase(), it) }
                    }
                    fun List<FfiSocialProfileSummary>.patchPresence(): List<FfiSocialProfileSummary> =
                        if (freshByHandle.isEmpty() || isEmpty()) this
                        else map { p -> freshByHandle[p.handle.lowercase()] ?: p }
                    val keepLocalPrivacy = socialProfileUpdateInFlight.get() > 0 ||
                        socialProfileUpdateGen.get() != profileGenAtStart
                    val patchedMyProfile = prev.myProfile?.let { me ->
                        val freshSelf = freshByHandle[me.profile.handle.lowercase()]
                        if (keepLocalPrivacy) {
                            if (freshSelf != null) {
                                me.copy(
                                    profile = me.profile.copy(
                                        followersCount = freshSelf.followersCount,
                                        followingCount = freshSelf.followingCount,
                                    ),
                                )
                            } else {
                                me
                            }
                        } else if (freshSelf != null) {
                            me.copy(profile = applyOptimisticSelfPresence(freshSelf))
                        } else {
                            me
                        }
                    }
                    val selfOverride = patchedMyProfile?.profile
                    fun List<FfiSocialProfileSummary>.patchSelfOverride(): List<FfiSocialProfileSummary> =
                        if (selfOverride == null || isEmpty()) this
                        else map { p -> if (p.isSelf) selfOverride else p }
                    val nextSelectedRaw = if (sameSelected) freshDetail else prev.selectedProfile
                    val nextSelected = nextSelectedRaw?.let { det ->
                        if (selfOverride != null && det.profile.isSelf) det.copy(profile = selfOverride) else det
                    }
                    prev.copy(
                        myProfile = patchedMyProfile,
                        feed = freshFeed ?: prev.feed,
                        friends = (freshFriends ?: prev.friends.patchPresence()).patchSelfOverride(),
                        myFollowers = (freshFollowers ?: prev.myFollowers.patchPresence()).patchSelfOverride(),
                        myFollowing = (freshFollowing ?: prev.myFollowing.patchPresence()).patchSelfOverride(),
                        followListProfiles = (if (sameFollowList) freshFollowList else prev.followListProfiles.patchPresence()).patchSelfOverride(),
                        searchResults = (if (sameQuery && freshPeople != null) freshPeople else prev.searchResults.patchPresence()).patchSelfOverride(),
                        selectedProfile = nextSelected,
                    )
                }
            } finally {
                socialPresencePollInFlight.set(false)
            }
        }
    }

    fun refreshSocialInboxAndThreadSilent(force: Boolean = false) {
        if (!force && !appForeground.get()) return
        if (!force && _socialState.value.authError != null) return
        val now = System.currentTimeMillis()
        if (!force && now < socialPollBackoffUntilMs) return
        val acquiredGate = !force && socialMessagesPollInFlight.compareAndSet(false, true)
        if (!force && !acquiredGate) return
        scope.launch {
            try {
                val handle = getOrCreateCore() ?: return@launch
                val snap = _socialState.value
                val inThread = !snap.activeGroupId.isNullOrBlank() || !snap.activePeerHandle.isNullOrBlank()
                if (inThread) {
                    val tSeq = socialThreadSeq.incrementAndGet()
                    val threadRes = when {
                        !snap.activeGroupId.isNullOrBlank() ->
                            runCatching { handle.socialThreadMessages(null, snap.activeGroupId, force) }
                        else ->
                            runCatching { handle.socialThreadMessages(snap.activePeerHandle, null, force) }
                    }
                    threadRes.onSuccess { thread ->
                        _socialState.update { prev ->
                            val sameThread = prev.activeGroupId == snap.activeGroupId && prev.activePeerHandle == snap.activePeerHandle
                            if (sameThread && socialThreadSeq.get() == tSeq) prev.copy(activeThread = thread) else prev
                        }
                    }.onFailure { err ->
                        val msg = err.message.orEmpty()
                        if (msg.contains("401") || msg.contains("429")) {
                            socialPollBackoffUntilMs = System.currentTimeMillis() + 60_000L
                        }
                    }
                    if (force) {
                        val iSeq = socialInboxSeq.incrementAndGet()
                        runCatching { handle.socialInbox() }
                            .onSuccess { inbox ->
                                _socialState.update { prev ->
                                    if (socialInboxSeq.get() == iSeq) prev.copy(inbox = inbox) else prev
                                }
                            }
                    }
                } else {
                    val iSeq = socialInboxSeq.incrementAndGet()
                    val inboxRes = runCatching { handle.socialInbox() }
                    inboxRes.onSuccess { inbox ->
                        _socialState.update { prev ->
                            if (socialInboxSeq.get() == iSeq) prev.copy(inbox = inbox) else prev
                        }
                    }.onFailure { err ->
                        val msg = err.message.orEmpty()
                        if (msg.contains("401") || msg.contains("429")) {
                            socialPollBackoffUntilMs = System.currentTimeMillis() + 60_000L
                        }
                    }
                }
            } finally {
                if (acquiredGate) {
                    socialMessagesPollInFlight.set(false)
                }
            }
        }
    }

    fun openSocialDmThread(rawHandle: String) {
        val clean = rawHandle.trim().removePrefix("@").lowercase()
        if (clean.length < 3) {
            postToast("Enter a valid @handle (3+ characters)")
            return
        }
        val tSeq = socialThreadSeq.incrementAndGet()
        val loadSeq = socialThreadLoadSeq.incrementAndGet()
        _socialState.update {
            it.copy(isLoading = true, activeGroupId = null, activePeerHandle = clean, activeThread = null)
        }
        scope.launch {
            val handle = getOrCreateCore()
            if (handle == null) {
                _socialState.update { prev ->
                    if (socialThreadLoadSeq.get() == loadSeq) prev.copy(isLoading = false) else prev
                }
                return@launch
            }
            runCatching { handle.socialThreadMessages(clean, null, true) }
                .onSuccess { thr ->
                    _socialState.update { prev ->
                        val isSameLoad = socialThreadLoadSeq.get() == loadSeq
                        val canApplyThread = socialThreadSeq.get() == tSeq &&
                            prev.activePeerHandle == clean &&
                            prev.activeGroupId == null
                        when {
                            canApplyThread && isSameLoad -> prev.copy(isLoading = false, activeThread = thr)
                            canApplyThread -> prev.copy(activeThread = thr)
                            isSameLoad -> prev.copy(isLoading = false)
                            else -> prev
                        }
                    }
                    val iSeq = socialInboxSeq.incrementAndGet()
                    runCatching { handle.socialInbox() }
                        .onSuccess { inb ->
                            _socialState.update { prev ->
                                if (socialInboxSeq.get() == iSeq) prev.copy(inbox = inb) else prev
                            }
                        }
                }
                .onFailure { err ->
                    _socialState.update { prev ->
                        if (socialThreadLoadSeq.get() == loadSeq) prev.copy(isLoading = false) else prev
                    }
                    postToast(humanizeUiError(err.message, context = "open chat"))
                }
        }
    }

    fun openSocialGroupThread(groupId: String) {
        val tSeq = socialThreadSeq.incrementAndGet()
        val loadSeq = socialThreadLoadSeq.incrementAndGet()
        _socialState.update {
            it.copy(isLoading = true, activePeerHandle = null, activeGroupId = groupId, activeThread = null)
        }
        scope.launch {
            val handle = getOrCreateCore()
            if (handle == null) {
                _socialState.update { prev ->
                    if (socialThreadLoadSeq.get() == loadSeq) prev.copy(isLoading = false) else prev
                }
                return@launch
            }
            runCatching { handle.socialThreadMessages(null, groupId, true) }
                .onSuccess { thr ->
                    _socialState.update { prev ->
                        val isSameLoad = socialThreadLoadSeq.get() == loadSeq
                        val canApplyThread = socialThreadSeq.get() == tSeq && prev.activeGroupId == groupId
                        when {
                            canApplyThread && isSameLoad -> prev.copy(isLoading = false, activeThread = thr)
                            canApplyThread -> prev.copy(activeThread = thr)
                            isSameLoad -> prev.copy(isLoading = false)
                            else -> prev
                        }
                    }
                    val iSeq = socialInboxSeq.incrementAndGet()
                    runCatching { handle.socialInbox() }
                        .onSuccess { inb ->
                            _socialState.update { prev ->
                                if (socialInboxSeq.get() == iSeq) prev.copy(inbox = inb) else prev
                            }
                        }
                }
                .onFailure { err ->
                    _socialState.update { prev ->
                        if (socialThreadLoadSeq.get() == loadSeq) prev.copy(isLoading = false) else prev
                    }
                    postToast(humanizeUiError(err.message, context = "open group"))
                }
        }
    }

    fun closeSocialActiveThread() {
        socialThreadSeq.incrementAndGet()
        socialThreadLoadSeq.incrementAndGet()
        _socialState.update { it.copy(isLoading = false, activePeerHandle = null, activeGroupId = null, activeThread = null) }
        refreshSocialInboxAndThreadSilent(force = true)
    }

    fun actOnSocialThread(peerHandle: String, decision: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialThreadAction(peerHandle, decision) }
                .onSuccess { status ->
                    when (status) {
                        "accepted" -> postToast("Conversation with @$peerHandle active")
                        "declined" -> postToast("Declined message request from @$peerHandle")
                        "blocked" -> postToast("Blocked @$peerHandle")
                    }
                    if (status == "declined" && _socialState.value.activePeerHandle == peerHandle) {
                        socialThreadSeq.incrementAndGet()
                        socialThreadLoadSeq.incrementAndGet()
                        _socialState.update { it.copy(isLoading = false, activePeerHandle = null, activeThread = null) }
                    } else if (_socialState.value.activePeerHandle == peerHandle && _socialState.value.activeGroupId == null) {
                        val tSeq = socialThreadSeq.incrementAndGet()
                        runCatching { handle.socialThreadMessages(peerHandle, null, true) }
                            .onSuccess { thr ->
                                _socialState.update { prev ->
                                    if (socialThreadSeq.get() == tSeq && prev.activePeerHandle == peerHandle && prev.activeGroupId == null) {
                                        prev.copy(activeThread = thr)
                                    } else {
                                        prev
                                    }
                                }
                            }
                    }
                    val iSeq = socialInboxSeq.incrementAndGet()
                    runCatching { handle.socialInbox() }
                        .onSuccess { inb ->
                            _socialState.update { prev ->
                                if (socialInboxSeq.get() == iSeq) prev.copy(inbox = inb) else prev
                            }
                        }
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "update chat request"))
                }
        }
    }

    fun reactToSocialMessage(messageId: Long, isGroup: Boolean, reactionKey: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialMessageReact(messageId, isGroup, reactionKey) }
                .onSuccess { updated ->
                    _socialState.update { prev ->
                        val thr = prev.activeThread ?: return@update prev
                        if (thr.isGroup != isGroup) return@update prev
                        val msgs = thr.messages.map { m ->
                            if (m.id == messageId) m.copy(reactions = updated) else m
                        }
                        prev.copy(activeThread = thr.copy(messages = msgs))
                    }
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "react to message"))
                }
        }
    }

    fun createSocialGroup(name: String, memberHandles: List<String>) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialGroupCreate(name.trim(), memberHandles) }
                .onSuccess { grp ->
                    postToast("Created group \"${grp.name}\"")
                    runCatching { handle.socialInbox() }
                        .onSuccess { inb -> _socialState.update { it.copy(inbox = inb) } }
                    openSocialGroupThread(grp.groupId)
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "create group"))
                }
        }
    }

    fun addSocialGroupMember(groupId: String, memberHandle: String) {
        val clean = memberHandle.trim().removePrefix("@").lowercase()
        if (clean.length < 3) {
            postToast("Enter a valid @handle")
            return
        }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialGroupAddMember(groupId, clean) }
                .onSuccess {
                    postToast("Added @$clean to group")
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "add member"))
                }
        }
    }

    fun leaveSocialGroup(groupId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialGroupLeave(groupId) }
                .onSuccess {
                    postToast("Left group chat")
                    if (_socialState.value.activeGroupId == groupId) {
                        socialThreadSeq.incrementAndGet()
                        socialThreadLoadSeq.incrementAndGet()
                    }
                    _socialState.update { prev ->
                        if (prev.activeGroupId == groupId) {
                            prev.copy(isLoading = false, activeGroupId = null, activeThread = null)
                        } else {
                            prev
                        }
                    }
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "leave group"))
                }
        }
    }

    fun renameSocialGroup(groupId: String, name: String) {
        val clean = name.trim()
        if (clean.length < 2) {
            postToast("Group name must be at least 2 characters")
            return
        }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialGroupRename(groupId, clean) }
                .onSuccess {
                    postToast("Renamed group to \"$clean\"")
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "rename group"))
                }
        }
    }

    fun removeSocialGroupMember(groupId: String, memberHandle: String) {
        val clean = memberHandle.trim().removePrefix("@").lowercase()
        if (clean.length < 3) return
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialGroupRemoveMember(groupId, clean) }
                .onSuccess {
                    postToast("Removed @$clean from group")
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "remove member"))
                }
        }
    }

    fun deleteSocialGroup(groupId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialGroupDelete(groupId) }
                .onSuccess {
                    postToast("Group deleted")
                    if (_socialState.value.activeGroupId == groupId) {
                        socialThreadSeq.incrementAndGet()
                        socialThreadLoadSeq.incrementAndGet()
                    }
                    _socialState.update { prev ->
                        if (prev.activeGroupId == groupId) {
                            prev.copy(isLoading = false, activeGroupId = null, activeThread = null)
                        } else {
                            prev
                        }
                    }
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "delete group"))
                }
        }
    }

    fun editSocialMessage(messageId: Long, isGroup: Boolean, body: String) {
        val clean = body.trim()
        if (clean.isEmpty()) {
            postToast("Message cannot be empty")
            return
        }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialMessageEdit(messageId, isGroup, clean) }
                .onSuccess {
                    postToast("Message updated")
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "edit message"))
                }
        }
    }

    fun deleteSocialMessage(messageId: Long, isGroup: Boolean) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialMessageDelete(messageId, isGroup) }
                .onSuccess {
                    postToast("Message deleted")
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "delete message"))
                }
        }
    }

    fun unpublishSocialPlaylist(playlistId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialUnpublishPlaylist(playlistId) }
                .onSuccess {
                    _socialState.update { it.copy(isLoading = false) }
                    postToast("Playlist unpublished from your public profile")
                    refreshSocialAll()
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "unpublish playlist"))
                }
        }
    }

    fun removeSocialFollower(followerHandle: String) {
        val clean = followerHandle.trim().removePrefix("@").lowercase()
        if (clean.length < 3) return
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialRemoveFollower(clean) }
                .onSuccess {
                    _socialState.update { prev ->
                        prev.copy(
                            myFollowers = prev.myFollowers.filterNot { it.handle.equals(clean, ignoreCase = true) },
                            followListProfiles = prev.followListProfiles.filterNot { it.handle.equals(clean, ignoreCase = true) },
                            friends = prev.friends.filterNot { it.handle.equals(clean, ignoreCase = true) },
                        )
                    }
                    postToast("Removed @$clean from followers")
                    refreshSocialAll()
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "remove follower"))
                }
        }
    }

    fun removeFromSocialJamQueue(index: Int) {
        val code = _socialState.value.activeJam?.roomCode ?: return
        if (index < 0) return
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialJamQueueRemove(code, index.toUInt()) }
                .onSuccess {
                    postToast("Removed track from Jam queue")
                    runCatching { handle.socialJamState(code) }
                        .onSuccess { room -> _socialState.update { it.copy(activeJam = room) } }
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "remove from Jam queue"))
                }
        }
    }

    fun loadSocialFriendsList(
        targetHandle: String? = null,
        title: String = "Mutual Friends",
        fromDiscover: Boolean = false,
    ) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialListFriends(targetHandle) }
                .onSuccess { list ->
                    _socialState.update {
                        it.copy(
                            isLoading = false,
                            friends = if (targetHandle.isNullOrBlank()) list else it.friends,
                            followListTitle = title,
                            followListKind = "friends",
                            followListTargetHandle = targetHandle,
                            followListProfiles = list,
                            followListFromDiscover = fromDiscover,
                        )
                    }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "load friends"))
                }
        }
    }

    fun loadSpotifyFollowList(followers: Boolean, targetUserId: String? = null, title: String? = null) {
        val kind = if (followers) "sp_followers" else "sp_following"
        val hdr = title ?: if (followers) "Spotify Followers" else "Spotify Following"
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update {
                it.copy(
                    isLoading = true,
                    followListKind = kind,
                    followListTitle = hdr,
                    followListTargetHandle = null,
                    followListFromDiscover = false,
                    spotifyFollowList = emptyList(),
                    spotifyFollowListNote = null,
                )
            }
            runCatching { handle.spotifyListFollows(followers, targetUserId) }
                .onSuccess { res ->
                    _socialState.update {
                        it.copy(
                            isLoading = false,
                            followListKind = kind,
                            followListTitle = hdr,
                            spotifyFollowList = res.profiles,
                            spotifyFollowListNote = res.note,
                        )
                    }
                    val note = res.note
                    if (res.profiles.isEmpty() && !note.isNullOrBlank()) {
                        postToast(note)
                    }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "load Spotify follows"))
                }
        }
    }

    fun updateSocialProfile(req: FfiSocialUpdateProfileRequest) {
        val gen = socialProfileUpdateGen.incrementAndGet()
        val myLifecycleGen = lifecycleGen.get()
        val isQuickPrivacy = req.handle == null &&
            req.displayName == null &&
            req.bio == null &&
            req.avatarUrl == null &&
            req.spotifyUserId == null &&
            (req.isPublic != null || req.shareActivity != null || req.privateSession != null)
        val prevSnapshot = _socialState.value.myProfile?.profile
        if (prevSnapshot != null && (req.isPublic != null || req.shareActivity != null || req.privateSession != null)) {
            val nextPub = req.isPublic ?: prevSnapshot.isPublic
            val nextAct = req.shareActivity ?: prevSnapshot.shareActivity
            val nextPriv = req.privateSession ?: prevSnapshot.privateSessionActive
            val hidingOnline = !nextPub || nextPriv
            val hidingListening = hidingOnline || !nextAct
            val optimistic = prevSnapshot.copy(
                isPublic = nextPub,
                shareActivity = nextAct,
                privateSessionActive = nextPriv,
                isOnline = if (hidingOnline) false else prevSnapshot.isOnline,
                nowPlayingActive = if (hidingListening) false else prevSnapshot.nowPlayingActive,
                nowPlayingTitle = if (hidingListening) null else prevSnapshot.nowPlayingTitle,
                nowPlayingArtist = if (hidingListening) null else prevSnapshot.nowPlayingArtist,
                nowPlayingTrackId = if (hidingListening) null else prevSnapshot.nowPlayingTrackId,
                nowPlayingThumbnailUrl = if (hidingListening) null else prevSnapshot.nowPlayingThumbnailUrl,
            )
            _socialState.update { prev ->
                val me = prev.myProfile ?: return@update prev
                val patchedSearch = prev.searchResults.map { p -> if (p.isSelf) optimistic else p }
                val patchedSel = prev.selectedProfile?.let { d -> if (d.profile.isSelf) d.copy(profile = optimistic) else d }
                prev.copy(
                    myProfile = me.copy(profile = optimistic),
                    searchResults = patchedSearch,
                    selectedProfile = patchedSel,
                )
            }
        }
        // Increment in-flight counters before dispatching to Dispatchers.IO so concurrent polls see them
        // immediately while guaranteeing ZERO blocking FFI/HTTP work ever executes on the Main Thread.
        socialProfileUpdateInFlight.incrementAndGet()
        if (!isQuickPrivacy) {
            socialNonQuickProfileLoads.incrementAndGet()
            _socialState.update { it.copy(isLoading = true) }
        }
        scope.launch(Dispatchers.IO) {
            try {
                socialProfileMutex.withLock {
                    val handle = getOrCreateCore() ?: return@withLock
                    runCatching { handle.socialUpdateProfile(req) }
                        .onSuccess { updated ->
                            lastConfirmedSocialProfile = updated
                            if (socialProfileUpdateGen.get() == gen) {
                                val effective = applyOptimisticSelfPresence(updated)
                                _socialState.update { prev ->
                                    val patchedSearch = prev.searchResults.map { p -> if (p.isSelf) effective else p }
                                    val patchedSel = prev.selectedProfile?.let { d ->
                                        if (d.profile.isSelf) d.copy(profile = effective) else d
                                    }
                                    prev.copy(
                                        myProfile = prev.myProfile?.copy(profile = effective)
                                            ?: FfiSocialMeBundle(profile = effective, publishedPlaylists = emptyList()),
                                        searchResults = patchedSearch,
                                        selectedProfile = patchedSel,
                                    )
                                }
                                postToast(if (isQuickPrivacy) "Saved privacy setting" else "Saved profile & privacy settings")
                                if (updated.isPublic && !updated.privateSessionActive) {
                                    sendCurrentPresenceNow(handle)
                                }
                            }
                        }
                        .onFailure { err ->
                            if (socialProfileUpdateGen.get() == gen) {
                                val rollback = (lastConfirmedSocialProfile ?: prevSnapshot)
                                    ?.let { applyOptimisticSelfPresence(it) }
                                _socialState.update { prev ->
                                    val revertedMe = if (rollback != null && prev.myProfile != null) {
                                        prev.myProfile.copy(profile = rollback)
                                    } else {
                                        prev.myProfile
                                    }
                                    val revertedSearch = if (rollback != null) {
                                        prev.searchResults.map { p -> if (p.isSelf) rollback else p }
                                    } else {
                                        prev.searchResults
                                    }
                                    val revertedSel = if (rollback != null) {
                                        prev.selectedProfile?.let { d -> if (d.profile.isSelf) d.copy(profile = rollback) else d }
                                    } else {
                                        prev.selectedProfile
                                    }
                                    prev.copy(
                                        myProfile = revertedMe,
                                        searchResults = revertedSearch,
                                        selectedProfile = revertedSel,
                                    )
                                }
                                postToast(humanizeUiError(err.message, context = "save profile"))
                            }
                        }
                }
            } finally {
                if (lifecycleGen.get() == myLifecycleGen) {
                    socialProfileUpdateInFlight.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
                    if (!isQuickPrivacy) {
                        val remaining = socialNonQuickProfileLoads.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
                        if (remaining == 0) {
                            _socialState.update { it.copy(isLoading = false) }
                        }
                    }
                }
            }
        }
    }

    fun searchSocialProfiles(query: String) {
        val trimmed = query.trim()
        if (trimmed.contains("open.spotify.com/user/", ignoreCase = true) ||
            trimmed.startsWith("spotify:user:", ignoreCase = true)
        ) {
            lookupSpotifyUserProfile(trimmed)
            return
        }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialSearchProfiles(trimmed) }
                .onSuccess { list ->
                    _socialState.update {
                        it.copy(
                            isLoading = false,
                            searchResults = list,
                            searchQuery = trimmed,
                            searchLabel = if (trimmed.isEmpty()) "People on Ferric" else "Results for \"$trimmed\"",
                            spotifySearchActive = false,
                            spotifySearchNote = null,
                        )
                    }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "search profiles"))
                }
        }
    }

    fun searchSpotifyUsers(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            postToast("Enter a Spotify display name, username, or profile link")
            return
        }
        if (trimmed.contains("open.spotify.com/user/", ignoreCase = true) ||
            trimmed.startsWith("spotify:user:", ignoreCase = true)
        ) {
            lookupSpotifyUserProfile(trimmed)
            return
        }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.spotifySearchUsers(trimmed) }
                .onSuccess { res ->
                    _socialState.update {
                        it.copy(
                            isLoading = false,
                            selectedProfile = null,
                            spotifyProfile = null,
                            activeBlend = null,
                            followListTitle = null,
                            followListKind = null,
                            followListTargetHandle = null,
                            followListProfiles = emptyList(),
                            followListFromDiscover = false,
                            spotifySearchActive = true,
                            spotifySearchResults = res.profiles,
                            spotifySearchNote = res.note,
                            searchLabel = "Spotify users for \"$trimmed\"",
                        )
                    }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "search Spotify users"))
                }
        }
    }

    fun lookupSpotifyUserProfile(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            postToast("Enter a Spotify username or paste open.spotify.com/user/<id> first")
            return
        }
        val effectiveInput = trimmed
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.spotifyLookupUserProfile(effectiveInput) }
                .onSuccess { prof ->
                    _socialState.update {
                        it.copy(
                            isLoading = false,
                            selectedProfile = null,
                            activeBlend = null,
                            followListTitle = null,
                            followListKind = null,
                            followListTargetHandle = null,
                            followListProfiles = emptyList(),
                            followListFromDiscover = false,
                            spotifyProfile = prof,
                        )
                    }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "lookup Spotify profile"))
                }
        }
    }

    fun openSocialProfile(handleName: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialGetProfile(handleName) }
                .onSuccess { detail ->
                    _socialState.update { prev ->
                        val keepBlend = prev.activeBlend?.takeIf {
                            it.friendHandle.equals(detail.profile.handle, ignoreCase = true)
                        }
                        val fresh = detail.profile
                        fun syncSummary(list: List<FfiSocialProfileSummary>): List<FfiSocialProfileSummary> =
                            list.map { item ->
                                if (item.handle.equals(fresh.handle, ignoreCase = true)) fresh else item
                            }
                        prev.copy(
                            isLoading = false,
                            spotifyProfile = null,
                            activeBlend = keepBlend,
                            followListTitle = null,
                            followListKind = null,
                            followListTargetHandle = null,
                            followListProfiles = emptyList(),
                            followListFromDiscover = false,
                            searchResults = syncSummary(prev.searchResults),
                            friends = syncSummary(prev.friends),
                            myFollowers = syncSummary(prev.myFollowers),
                            myFollowing = syncSummary(prev.myFollowing),
                            selectedProfile = detail,
                        )
                    }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "open profile"))
                }
        }
    }

    fun clearSelectedSocialProfile() {
        _socialState.update {
            it.copy(selectedProfile = null, spotifyProfile = null, activeBlend = null)
        }
    }

    fun toggleSocialFollow(targetHandle: String, follow: Boolean) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialFollow(targetHandle, follow) }
                .onSuccess { out ->
                    _socialState.update { prev ->
                        val updatedSelected = prev.selectedProfile?.let { det ->
                            if (det.profile.handle == targetHandle) {
                                det.copy(
                                    profile = det.profile.copy(
                                        isFollowing = out.following,
                                        isFriend = out.following && det.profile.followsYou,
                                        followersCount = out.followersCount,
                                    ),
                                )
                            } else {
                                det
                            }
                        }
                        val patchList: (List<FfiSocialProfileSummary>) -> List<FfiSocialProfileSummary> = { xs ->
                            xs.map { p ->
                                if (p.handle == targetHandle) {
                                    p.copy(
                                        isFollowing = out.following,
                                        isFriend = out.following && p.followsYou,
                                        followersCount = out.followersCount,
                                    )
                                } else {
                                    p
                                }
                            }
                        }
                        prev.copy(
                            selectedProfile = updatedSelected,
                            friends = patchList(prev.friends),
                            myFollowers = patchList(prev.myFollowers),
                            myFollowing = patchList(prev.myFollowing),
                            followListProfiles = patchList(prev.followListProfiles),
                            searchResults = patchList(prev.searchResults),
                        )
                    }
                    postToast(if (out.following) "Followed @$targetHandle" else "Unfollowed @$targetHandle")
                    refreshSocialAll()
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "follow user"))
                }
        }
    }

    fun toggleSpotifyFollowUser(userId: String, follow: Boolean) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.spotifyFollowUser(userId, follow) }
                .onSuccess {
                    _socialState.update { prev ->
                        val sp = prev.spotifyProfile
                        if (sp != null && sp.userId == userId) {
                            prev.copy(spotifyProfile = sp.copy(isFollowing = follow))
                        } else {
                            prev
                        }
                    }
                    postToast(if (follow) "Followed on Spotify" else "Unfollowed on Spotify")
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "follow Spotify user"))
                }
        }
    }

    fun loadSocialFollowList(
        targetHandle: String?,
        followers: Boolean,
        title: String,
        fromDiscover: Boolean = false,
    ) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialListFollows(targetHandle, followers) }
                .onSuccess { list ->
                    _socialState.update {
                        it.copy(
                            isLoading = false,
                            followListTitle = title,
                            followListKind = if (followers) "followers" else "following",
                            followListTargetHandle = targetHandle,
                            followListProfiles = list,
                            followListFromDiscover = fromDiscover,
                        )
                    }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "load follows"))
                }
        }
    }

    fun closeSocialFollowList() {
        _socialState.update {
            it.copy(
                followListTitle = null,
                followListKind = null,
                followListTargetHandle = null,
                followListProfiles = emptyList(),
                followListFromDiscover = false,
            )
        }
    }

    fun publishPlaylistToSocial(playlistId: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialPublishPlaylist(playlistId) }
                .onSuccess { published ->
                    _socialState.update { prev -> prev.copy(isLoading = false) }
                    postToast("Published \"${published.title}\" — visible on your profile & ready to share in Messages")
                    refreshSocialAll()
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "publish playlist"))
                }
        }
    }

    fun saveSocialSharedPlaylist(playlistId: String) {
        val saveKey = "social:$playlistId"
        if (!inFlightPlaylistSaves.add(saveKey)) return
        scope.launch {
            try {
                val handle = getOrCreateCore() ?: return@launch
                runCatching { handle.socialSaveSharedPlaylist(playlistId) }
                    .onFailure { err ->
                        postToast(humanizeUiError(err.message, context = "save shared playlist"))
                    }
            } finally {
                inFlightPlaylistSaves.remove(saveKey)
            }
        }
    }

    fun followAndImportSpotifyPlaylist(playlistId: String) {
        val saveKey = "sp:$playlistId"
        if (!inFlightPlaylistSaves.add(saveKey)) return
        scope.launch {
            try {
                val handle = getOrCreateCore() ?: return@launch
                runCatching { handle.spotifyFollowAndImportPlaylist(playlistId) }
                    .onFailure { err ->
                        postToast(humanizeUiError(err.message, context = "save Spotify playlist"))
                    }
            } finally {
                inFlightPlaylistSaves.remove(saveKey)
            }
        }
    }

    fun createSocialBlend(friendHandle: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialBlend(friendHandle) }
                .onSuccess { blend ->
                    _socialState.update { it.copy(isLoading = false, activeBlend = blend) }
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "create Blend"))
                }
        }
    }

    fun clearSocialBlend() {
        _socialState.update { it.copy(activeBlend = null) }
    }

    fun saveSocialBlendPlaylist(blend: FfiSocialBlendBundle) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialSaveBlendPlaylist(blend) }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "save Blend playlist"))
                }
        }
    }

    fun playSocialSharedTracks(
        shared: List<FfiSocialSharedTrack>,
        startIndex: Int,
        contextLabel: String,
        seekMs: Long? = null,
    ) {
        if (shared.isEmpty()) return
        val existingById = (_uiState.value.tracks + _uiState.value.likedTracks + _uiState.value.recentTracks)
            .associateBy { it.id }
        val resolved = shared.map { s ->
            existingById[s.trackId] ?: run {
                val isSp = s.trackId.startsWith("spotify:") || s.trackId.startsWith("sp:track:") || s.spotifyId != null
                val spId = s.spotifyId ?: s.trackId.removePrefix("spotify:")
                    .takeIf { s.trackId.startsWith("spotify:") }
                    ?: s.trackId.removePrefix("sp:track:").takeIf { s.trackId.startsWith("sp:track:") }
                val ytId = s.youtubeVideoId ?: s.trackId.removePrefix("ytm:")
                    .takeIf { s.trackId.startsWith("ytm:") }
                    ?: s.trackId.removePrefix("yt:video:").takeIf { s.trackId.startsWith("yt:video:") }
                FfiTrack(
                    id = s.trackId,
                    title = s.title,
                    artist = s.artist,
                    album = s.album,
                    durationMs = s.durationMs,
                    path = null,
                    source = if (isSp) FfiTrackSource.SPOTIFY else FfiTrackSource.YOU_TUBE_MUSIC,
                    codec = "OPUS",
                    sampleRate = 48_000u,
                    bitDepth = 16u,
                    bitrateKbps = 160u,
                    spotifyId = spId,
                    youtubeVideoId = ytId,
                    thumbnailUrl = s.thumbnailUrl,
                    replayGainDb = 0,
                    liked = false,
                )
            }
        }
        val idx = startIndex.coerceIn(0, resolved.lastIndex)
        playQueue(resolved, idx, contextLabel)
        if (seekMs != null && seekMs > 1_500L) {
            scope.launch {
                delay(1_200L)
                seekTo(seekMs)
            }
        }
    }

    fun sendSocialMessage(req: FfiSocialSendMessageRequest) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialMessageSend(req) }
                .onSuccess {
                    if (!req.groupId.isNullOrBlank()) {
                        postToast("Sent to group")
                    } else {
                        postToast("Sent to @${req.recipientHandle.trim().removePrefix("@")}")
                    }
                    refreshSocialInboxAndThreadSilent(force = true)
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "send message"))
                }
        }
    }

    fun createSocialJam(roomName: String, allowGuestControl: Boolean) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialJamCreate(roomName, allowGuestControl) }
                .onSuccess { room ->
                    _socialState.update { it.copy(isLoading = false, activeJam = room) }
                    postToast("Jam started · Code ${room.roomCode}")
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "start Jam"))
                }
        }
    }

    fun joinSocialJam(roomCode: String) {
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            _socialState.update { it.copy(isLoading = true) }
            runCatching { handle.socialJamJoin(roomCode.trim().uppercase()) }
                .onSuccess { room ->
                    _socialState.update { it.copy(isLoading = false, activeJam = room) }
                    postToast("Joined Jam ${room.roomCode}")
                }
                .onFailure { err ->
                    _socialState.update { it.copy(isLoading = false) }
                    postToast(humanizeUiError(err.message, context = "join Jam"))
                }
        }
    }

    fun refreshSocialJam() {
        if (!appForeground.get()) return
        if (_socialState.value.authError != null) return
        if (System.currentTimeMillis() < socialPollBackoffUntilMs) return
        val code = _socialState.value.activeJam?.roomCode ?: return
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialJamState(code) }
                .onSuccess { room -> _socialState.update { it.copy(activeJam = room) } }
                .onFailure { err ->
                    val msg = err.message.orEmpty()
                    if (msg.contains("401") || msg.contains("429")) {
                        socialPollBackoffUntilMs = System.currentTimeMillis() + 60_000L
                    }
                }
        }
    }

    fun syncSocialJamPush(allowGuestControl: Boolean? = null) {
        val code = _socialState.value.activeJam?.roomCode ?: return
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialJamSync(code, allowGuestControl) }
                .onSuccess {
                    if (allowGuestControl != null) {
                        postToast(if (allowGuestControl) "Guests can now control Jam" else "Host-only control enabled")
                    } else {
                        postToast("Pushed playback to Jam $code")
                    }
                    runCatching { handle.socialJamState(code) }
                        .onSuccess { room -> _socialState.update { it.copy(activeJam = room) } }
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "sync Jam"))
                }
        }
    }

    fun addCurrentToSocialJamQueue() {
        val code = _socialState.value.activeJam?.roomCode ?: return
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialJamQueueAdd(code, _uiState.value.currentTrack) }
                .onSuccess {
                    runCatching { handle.socialJamState(code) }
                        .onSuccess { room -> _socialState.update { it.copy(activeJam = room) } }
                }
                .onFailure { err ->
                    postToast(humanizeUiError(err.message, context = "add to Jam queue"))
                }
        }
    }

    fun leaveSocialJam() {
        val code = _socialState.value.activeJam?.roomCode ?: return
        _socialState.update { it.copy(activeJam = null) }
        scope.launch {
            val handle = getOrCreateCore() ?: return@launch
            runCatching { handle.socialJamLeave(code) }
            postToast("Left Jam $code")
        }
    }

    fun markUpdateNeedsPermission(tag: String, apkPath: String) {
        _uiState.update {
            it.copy(
                updateInstallState = ApkInstallStatus.NeedsInstallPermission(tag, apkPath),
                statusMessage = "Allow \"Install unknown apps\" for Ferric to continue updating",
            )
        }
    }

    fun markUpdateInstalling(tag: String, apkPath: String) {
        _uiState.update {
            it.copy(updateInstallState = ApkInstallStatus.Installing(tag, apkPath))
        }
    }

    fun markUpdateInstallFailed(tag: String, message: String) {
        val clean = humanizeUiError(message, context = "install update")
        _uiState.update {
            it.copy(
                updateInstallState = ApkInstallStatus.Failed(tag, clean),
                statusMessage = clean,
            )
        }
    }

    companion object {
        private const val PREFS_DEVICE = "ferric_device"
        private const val PREF_AUTO_CHECK_UPDATES = "auto_check_updates"
        private const val PREF_SKIPPED_UPDATE_TAG = "skipped_update_tag"
    }

    fun shutdown(blocking: Boolean = false) {
        runCatching { core?.socialUpdateIdlePresence(false) }
        silentSpotifyRefresher.cancel()
        bootstrapped.set(false)
        lifecycleGen.incrementAndGet()
        replaceJob(presenceHeartbeatJob, null)
        replaceJob(connectVolumeJob, null)
        connectVolumeRunning.set(false)
        pendingConnectVol = null
        replaceJob(localSearchJob, null)
        replaceJob(onlineSearchJob, null)
        replaceJob(autoEqSearchJob, null)
        replaceJob(sleepTimerPollJob, null)
        replaceJob(remoteProgressJob, null)
        replaceJob(updateDownloadJob, null)
        clearLocalPlaybackStartTimeout()
        remoteTickerKey = ""
        lastExtractedArtUrl = null
        extendAttemptTrackId = null
        extendAttemptUpNextSize = -1
        scope.coroutineContext.cancelChildren()
        registeredNetworkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        registeredNetworkCallback = null
        netCallbackFirstPass.set(true)
        nsdHelper.shutdown()
        val emptyState = PlaybackUiState()
        _uiState.update { prev ->
            prev.asStoppedDisplayState().copy(
                isReady = false,
                currentTrack = null,
                upNext = emptyList(),
                queueHistory = emptyList(),
                activeDetail = null,
                lyricsState = emptyState.lyricsState,
                videoStreams = emptyState.videoStreams,
                updateInstallState = ApkInstallStatus.Idle,
                miniPlayerDismissed = false,
                positionMs = 0L,
                durationMs = 0L,
                connectState = prev.connectState.copy(
                    activeSpeakerId = prev.connectState.localDeviceId,
                    isLocalActiveSpeaker = true,
                    relayConnected = false,
                    peers = emptyList(),
                    activeRemoteQueue = emptyList(),
                    activeRemoteQueueIndex = 0u,
                ),
            )
        }
        _playbackProgress.update {
            it.copy(
                positionMs = 0L,
                durationMs = 0L,
                spectrumBins = List(8) { 0 },
            )
        }
        _socialState.value = SocialUiState()
        detailOpenSeq.incrementAndGet()
        expectedAsyncDetailSeq.set(0L)
        expectedAsyncDetailId.set(null)
        socialProfileUpdateGen.incrementAndGet()
        socialProfileUpdateInFlight.set(0)
        socialNonQuickProfileLoads.set(0)
        socialPresencePollInFlight.set(false)
        socialMessagesPollInFlight.set(false)
        lastConfirmedSocialProfile = null
        lastSocialFullRefreshAtMs = 0L
        socialPollBackoffUntilMs = 0L
        val oldCore = synchronized(coreLock) {
            val c = core
            core = null
            c
        }
        val teardown = Runnable {
            runCatching { oldCore?.shutdown() }
        }
        if (blocking) {
            val worker = Thread(teardown, "ferric-core-shutdown").apply { isDaemon = true }
            worker.start()
            runCatching { worker.join(1_500L) }
        } else {
            scope.launch(Dispatchers.IO) { teardown.run() }
        }
    }

    private fun syncOpenRecentsDetail(state: PlaybackUiState, recent: List<FfiTrack>): PlaybackUiState {
        val det = state.activeDetail ?: return state
        val isRecentsView = det.id.equals("collection:recently played", ignoreCase = true) ||
            det.id.equals("collection:listening history", ignoreCase = true)
        if (!isRecentsView) return state
        val sorted = when (state.detailSort) {
            FfiDetailSort.ORIGINAL -> recent
            FfiDetailSort.TITLE -> recent.sortedBy { it.title.lowercase() }
            FfiDetailSort.ARTIST -> recent.sortedBy { it.artist.lowercase() }
            FfiDetailSort.DURATION -> recent.sortedBy { it.durationMs }
        }
        val subtitle = if (det.id.equals("collection:listening history", ignoreCase = true)) {
            "${recent.size} recent tracks"
        } else {
            "${recent.size} songs"
        }
        return state.copy(
            activeDetail = det.copy(subtitle = subtitle, tracks = sorted),
            originalDetailTracks = recent,
        )
    }

    private fun refreshLibraryInternal() {
        val handle = core ?: return
        val filter = _uiState.value.playlistSourceFilter
        val sort = _uiState.value.playlistSort
        val songs = runCatching { handle.listSongs("") }.getOrDefault(emptyList())
        val liked = runCatching { handle.listLikedSongs() }.getOrDefault(emptyList())
        val recent = runCatching { handle.listRecentSongs() }.getOrDefault(emptyList())
        val local = runCatching { handle.listLocalSongs() }.getOrDefault(emptyList())
        val offline = runCatching { handle.listOfflineTracks() }.getOrDefault(emptyList())
        val offlineIds = runCatching { handle.listOfflineTrackIds().toSet() }.getOrDefault(emptySet())
        val playlists = runCatching { handle.listPlaylistsFiltered(filter, sort) }.getOrDefault(emptyList())
        val allPlaylists = runCatching { handle.listPlaylists() }.getOrDefault(playlists)
        val albums = runCatching { handle.listAlbums() }.getOrDefault(emptyList())
        val artists = runCatching { handle.listArtists() }.getOrDefault(emptyList())
        val currentRes = runCatching { handle.getCurrentTrack() }
        val upNextRes = runCatching { handle.getUpNext(250u) }
        val tzOffsetSecs = (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L)
        val statsRes = runCatching { handle.getListeningStats(tzOffsetSecs) }.getOrNull()
        val openRecapYear = _uiState.value.annualRecap?.year
        val recapRes = if (openRecapYear != null) {
            runCatching { handle.getAnnualRecap(openRecapYear, tzOffsetSecs) }.getOrNull()
        } else {
            null
        }
        _uiState.update {
            syncOpenRecentsDetail(
                it.copy(
                    tracks = songs,
                    likedTracks = liked,
                    recentTracks = recent,
                    localTracks = local,
                    offlineTracks = offline,
                    offlineTrackIds = offlineIds,
                    playlists = playlists,
                    allPlaylists = allPlaylists,
                    libraryRevision = it.libraryRevision + 1L,
                    albums = albums,
                    artists = artists,
                    listeningStats = statsRes ?: it.listeningStats,
                    annualRecap = recapRes ?: it.annualRecap,
                    currentTrack = if (currentRes.isSuccess) currentRes.getOrNull() else it.currentTrack,
                    upNext = upNextRes.getOrNull() ?: it.upNext,
                ),
                recent,
            )
        }
        FerricWidgetUpdater.updateAll(appContext, _uiState.value)
    }
}
