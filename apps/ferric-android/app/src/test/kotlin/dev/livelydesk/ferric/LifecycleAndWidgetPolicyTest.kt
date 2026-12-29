package dev.livelydesk.ferric

import dev.livelydesk.ferric.core.ApkInstallStatus
import dev.livelydesk.ferric.core.InAppApkInstaller
import dev.livelydesk.ferric.core.PlaybackUiState
import dev.livelydesk.ferric.core.humanizeUiError
import dev.livelydesk.ferric.core.activeDisplayIsPlaying
import dev.livelydesk.ferric.core.applyDownloadProgressUpdate
import dev.livelydesk.ferric.core.asStoppedDisplayState
import dev.livelydesk.ferric.core.reconstructFfiTrackFromWidgetCache
import dev.livelydesk.ferric.core.resolveResumeCandidateIds
import dev.livelydesk.ferric.core.runCatchingCancelSafe
import dev.livelydesk.ferric.core.shouldHandleSearchBackToBrowse
import dev.livelydesk.ferric.core.shouldPreserveSessionOnBack
import dev.livelydesk.ferric.core.shouldResumeLocalTrackOnPlay
import dev.livelydesk.ferric.core.shouldTriggerAutoQueueExtend
import dev.livelydesk.ferric.playback.isTrustedMediaController
import dev.livelydesk.ferric.playback.resolveForegroundActiveAfterNotificationUpdate
import dev.livelydesk.ferric.playback.shouldForwardBridgePlayerCommand
import dev.livelydesk.ferric.ui.components.LaunchSplashTimings
import dev.livelydesk.ferric.ui.components.computePostMountHoldDelayMs
import dev.livelydesk.ferric.ui.components.computeSplashCharRevealProgress
import dev.livelydesk.ferric.ui.components.hasShareableTrackLink
import dev.livelydesk.ferric.ui.screens.computeSharePreviewAudioGain
import dev.livelydesk.ferric.util.CollageCardVariant
import dev.livelydesk.ferric.util.PosterParticleEffect
import dev.livelydesk.ferric.util.ShareCardStyle
import dev.livelydesk.ferric.util.SubjectCutoutEffect
import dev.livelydesk.ferric.util.SubjectCutoutHelper
import dev.livelydesk.ferric.util.SubjectCutoutSource
import dev.livelydesk.ferric.util.SubjectDetectionMode
import dev.livelydesk.ferric.widget.ACTION_WIDGET_LIKE
import dev.livelydesk.ferric.widget.ACTION_WIDGET_NEXT
import dev.livelydesk.ferric.widget.ACTION_WIDGET_PLAY_PAUSE
import dev.livelydesk.ferric.widget.ACTION_WIDGET_PREV
import dev.livelydesk.ferric.widget.CachedWidgetTrack
import dev.livelydesk.ferric.widget.computeSafeWidgetBgDimensions
import dev.livelydesk.ferric.widget.shouldLaunchWidgetActionViaForegroundService
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.ferric_mobile_ffi.FfiConnectPeer
import uniffi.ferric_mobile_ffi.FfiConnectState
import uniffi.ferric_mobile_ffi.FfiDeviceKind
import uniffi.ferric_mobile_ffi.FfiRepeatMode
import uniffi.ferric_mobile_ffi.FfiTrack
import uniffi.ferric_mobile_ffi.FfiTrackSource

class LifecycleAndWidgetPolicyTest {
    private fun makeRemotePlayingState(
        localPlaying: Boolean = false,
        remotePlaying: Boolean = true,
        connectEnabled: Boolean = true,
        peerConnected: Boolean = true,
    ): PlaybackUiState {
        val peer = FfiConnectPeer(
            deviceId = "desktop_1",
            deviceName = "Workstation",
            deviceKind = FfiDeviceKind.DESKTOP,
            addr = "192.168.1.50:43821",
            connected = peerConnected,
            viaRelay = false,
            isActiveSpeaker = peerConnected,
            isPlaying = remotePlaying,
            volumeNorm = 0.8f,
            activeTrackId = "trk_remote_1",
            nowPlayingTitle = "Midnight City",
            nowPlayingArtist = "M83",
            nowPlayingThumbnailUrl = null,
            positionMs = 45_000uL,
            durationMs = 240_000uL,
            anchorUtcMs = 1_700_000_000_000L,
            repeatMode = FfiRepeatMode.OFF,
            shuffleEnabled = false,
        )
        return PlaybackUiState(
            isPlaying = localPlaying,
            connectState = FfiConnectState(
                enabled = connectEnabled,
                localDeviceId = "phone_1",
                localDeviceName = "Pixel",
                localDeviceKind = FfiDeviceKind.PHONE,
                localIp = "192.168.1.10",
                localTcpPort = 43822u,
                roomTagsHex = "",
                activeSpeakerId = if (peerConnected) "desktop_1" else "phone_1",
                isLocalActiveSpeaker = !peerConnected,
                isAccountReady = true,
                relayConnected = true,
                peers = listOf(peer),
                pendingApprovals = emptyList(),
                trustedDevices = emptyList(),
                activeRemoteQueue = emptyList(),
                activeRemoteQueueIndex = 0u,
            ),
        )
    }

    @Test
    fun stoppedDisplayStateClearsLocalAndRemotePlayingForWidgetTeardown() {
        val remotePlaying = makeRemotePlayingState(localPlaying = false, remotePlaying = true)
        assertTrue(remotePlaying.activeDisplayIsPlaying())
        val stoppedRemote = remotePlaying.asStoppedDisplayState()
        assertFalse(stoppedRemote.activeDisplayIsPlaying())
        assertFalse(stoppedRemote.isPlaying)

        val localPlaying = PlaybackUiState(isPlaying = true)
        assertTrue(localPlaying.activeDisplayIsPlaying())
        assertFalse(localPlaying.asStoppedDisplayState().activeDisplayIsPlaying())
    }

    @Test
    fun preserveSessionOnBackCoversLocalPlaybackAndActiveOrLinkedConnect() {
        assertFalse(PlaybackUiState(isPlaying = false).shouldPreserveSessionOnBack())
        assertTrue(PlaybackUiState(isPlaying = true).shouldPreserveSessionOnBack())
        assertTrue(
            PlaybackUiState(isPlaying = false, isStartingLocalPlayback = true)
                .shouldPreserveSessionOnBack(),
        )

        val remotePausedButLinked = makeRemotePlayingState(
            localPlaying = false,
            remotePlaying = false,
            connectEnabled = true,
            peerConnected = true,
        )
        assertTrue(remotePausedButLinked.shouldPreserveSessionOnBack())

        val disabledConnect = makeRemotePlayingState(
            localPlaying = false,
            remotePlaying = true,
            connectEnabled = false,
            peerConnected = true,
        )
        assertFalse(disabledConnect.shouldPreserveSessionOnBack())
    }

    @Test
    fun media3PlayInternalNeverResumesLocalTrackOverRemoteSpeaker() {
        assertTrue(shouldResumeLocalTrackOnPlay(isLocalActiveSpeaker = true, currentTrackId = null))
        assertFalse(shouldResumeLocalTrackOnPlay(isLocalActiveSpeaker = true, currentTrackId = "trk_1"))
        assertFalse(shouldResumeLocalTrackOnPlay(isLocalActiveSpeaker = false, currentTrackId = null))
    }

    @Test
    fun mediaSessionTrustPolicyRejectsThirdPartyUntrustedPackages() {
        assertTrue(
            isTrustedMediaController(
                ownPackage = "dev.livelydesk.ferric",
                myUid = 10123,
                controllerPackage = "dev.livelydesk.ferric",
                controllerUid = 10123,
                isTrusted = false,
                isNotificationOrAuto = false,
            ),
        )
        assertTrue(
            isTrustedMediaController(
                ownPackage = "dev.livelydesk.ferric",
                myUid = 10123,
                controllerPackage = "com.android.systemui",
                controllerUid = 1000,
                isTrusted = false,
                isNotificationOrAuto = true,
            ),
        )
        assertFalse(
            isTrustedMediaController(
                ownPackage = "dev.livelydesk.ferric",
                myUid = 10123,
                controllerPackage = "com.random.thirdparty",
                controllerUid = 10456,
                isTrusted = false,
                isNotificationOrAuto = false,
            ),
        )
    }

    @Test
    fun widgetBitmapDimensionsRespectSystemServerMemoryBudget() {
        val (wLow, hLow, _) = computeSafeWidgetBgDimensions(
            wDp = 360,
            hDp = 220,
            density = 2.0f,
            displayWidthPx = 720,
            displayHeightPx = 1280,
        )
        assertTrue(wLow * hLow * 4 <= 720_000)

        val (wHigh, hHigh, _) = computeSafeWidgetBgDimensions(
            wDp = 340,
            hDp = 175,
            density = 3.0f,
            displayWidthPx = 1440,
            displayHeightPx = 3120,
        )
        assertTrue(wHigh * hHigh * 4 <= 720_000)
        assertEquals(560, wHigh.coerceAtMost(560))

        // Narrow 1-column / short widget must never inflate pxPerDp past bevel/corner upper bounds.
        val (wNarrow, hNarrow, pxPerDpNarrow) = computeSafeWidgetBgDimensions(
            wDp = 48,
            hDp = 50,
            density = 3.0f,
            displayWidthPx = 1080,
            displayHeightPx = 2400,
        )
        val usableMinNarrow = (minOf(wNarrow, hNarrow) - 3f).coerceAtLeast(8f)
        assertTrue(10f * pxPerDpNarrow <= usableMinNarrow * 0.46f)
        assertTrue(4f * pxPerDpNarrow <= usableMinNarrow * 0.5f)
    }

    @Test
    fun taskRemovalTeardownSuppressesRemoteBridgeCommands() {
        assertFalse(shouldForwardBridgePlayerCommand(suppressForTeardown = true))
        assertTrue(shouldForwardBridgePlayerCommand(suppressForTeardown = false))
    }

    @Test
    fun downloadProgressSentinelClearsStuckEntry() {
        val initial = mapOf("trk_a" to 25)
        val updated = applyDownloadProgressUpdate(initial, "trk_b", 20u)
        assertEquals(20, updated["trk_b"])

        val completed = applyDownloadProgressUpdate(updated, "trk_b", 100u)
        assertFalse(completed.containsKey("trk_b"))
        assertEquals(25, completed["trk_a"])

        val failedSentinel = applyDownloadProgressUpdate(completed, "trk_a", 255u)
        assertTrue(failedSentinel.isEmpty())
    }

    @Test
    fun queueAutoExtendGuardStopsInfiniteRetryOnExhaustionOrSameAnchor() {
        val anchor = "trk_1" to 4
        assertTrue(
            shouldTriggerAutoQueueExtend(
                isRemote = false,
                nearEnd = true,
                isExtending = false,
                isExhausted = false,
                hasCurrentTrack = true,
                currentAnchor = anchor,
                lastAttemptAnchor = null,
            ),
        )
        assertFalse(
            shouldTriggerAutoQueueExtend(
                isRemote = false,
                nearEnd = true,
                isExtending = false,
                isExhausted = false,
                hasCurrentTrack = true,
                currentAnchor = anchor,
                lastAttemptAnchor = anchor,
            ),
        )
        assertFalse(
            shouldTriggerAutoQueueExtend(
                isRemote = false,
                nearEnd = true,
                isExtending = false,
                isExhausted = true,
                hasCurrentTrack = true,
                currentAnchor = "trk_1" to 8,
                lastAttemptAnchor = anchor,
            ),
        )
        assertFalse(
            shouldTriggerAutoQueueExtend(
                isRemote = true,
                nearEnd = true,
                isExtending = false,
                isExhausted = false,
                hasCurrentTrack = true,
                currentAnchor = anchor,
                lastAttemptAnchor = null,
            ),
        )
    }

    @Test
    fun searchBackReturnsToBrowseAllBeforeClosingApp() {
        assertTrue(
            shouldHandleSearchBackToBrowse(
                isSearchTab = true,
                hasDetail = false,
                showFullPlayer = false,
                showShareCard = false,
                hasActiveSheets = false,
                showLaunchSplash = false,
                hasUpdatePopup = false,
                query = "Pop",
                activeGenre = "Pop",
                resultQuery = "Pop",
            ),
        )
        assertFalse(
            shouldHandleSearchBackToBrowse(
                isSearchTab = true,
                hasDetail = false,
                showFullPlayer = false,
                showShareCard = false,
                hasActiveSheets = false,
                showLaunchSplash = false,
                hasUpdatePopup = false,
                query = "",
                activeGenre = null,
                resultQuery = "",
            ),
        )
        assertFalse(
            shouldHandleSearchBackToBrowse(
                isSearchTab = true,
                hasDetail = true,
                showFullPlayer = false,
                showShareCard = false,
                hasActiveSheets = false,
                showLaunchSplash = false,
                hasUpdatePopup = false,
                query = "Rock",
                activeGenre = null,
                resultQuery = "Rock",
            ),
        )
    }

    @Test
    fun hasShareableTrackLinkGatesLocalAndSubsonicTracks() {
        val localTrack = FfiTrack(
            id = "local:1",
            title = "Local Song",
            artist = "Artist",
            album = "Album",
            durationMs = 180_000uL,
            path = "/music/song.flac",
            source = FfiTrackSource.LOCAL,
            codec = "FLAC",
            sampleRate = 44100u,
            bitDepth = 16u,
            bitrateKbps = 900u,
            spotifyId = null,
            youtubeVideoId = null,
            thumbnailUrl = null,
            replayGainDb = 0,
            liked = false,
        )
        assertFalse(hasShareableTrackLink(localTrack))

        val subsonicTrack = localTrack.copy(
            id = "subsonic:abcd1234:99",
            path = null,
            source = FfiTrackSource.SUBSONIC,
        )
        assertFalse(hasShareableTrackLink(subsonicTrack))

        val spotifyTrack = localTrack.copy(
            id = "sp:1",
            source = FfiTrackSource.SPOTIFY,
            spotifyId = "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
        )
        assertTrue(hasShareableTrackLink(spotifyTrack))

        val ytmTrack = localTrack.copy(
            id = "yt:video:dQw4w9WgXcQ",
            source = FfiTrackSource.YOU_TUBE_MUSIC,
            youtubeVideoId = "dQw4w9WgXcQ",
        )
        assertTrue(hasShareableTrackLink(ytmTrack))

        val malformed = localTrack.copy(youtubeVideoId = "bad/id?foo=bar")
        assertFalse(hasShareableTrackLink(malformed))
    }

    @Test
    fun runCatchingCancelSafeRethrowsCancellationAndCapturesErrors() {
        val captured = runCatchingCancelSafe<Int> {
            throw IllegalStateException("boom")
        }
        assertTrue(captured.isFailure)
        assertEquals("boom", captured.exceptionOrNull()?.message)

        var threwCancellation = false
        try {
            runCatchingCancelSafe<Unit> {
                throw CancellationException("job cancelled")
            }
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue(threwCancellation)
    }

    @Test
    fun inAppApkVersionNormalizationAndStatusesWork() {
        assertEquals("0.1.4", InAppApkInstaller.normalizeAppVersion("0.1.4-debug"))
        assertEquals("0.1.4", InAppApkInstaller.normalizeAppVersion(" 0.1.4 "))
        val dl = ApkInstallStatus.Downloading(tag = "v0.1.4", percent = 42)
        assertEquals(42, dl.percent)
        val ready = ApkInstallStatus.ReadyToInstall(tag = "v0.1.4", apkPath = "/cache/update.apk")
        assertEquals("v0.1.4", ready.tag)
        val ui = PlaybackUiState()
        assertEquals(ApkInstallStatus.Idle, ui.updateInstallState)
    }

    @Test
    fun humanizeUiErrorMapsTechnicalTransportErrorsCleanly() {
        assertEquals(
            "You're offline. Couldn't check for updates — check your internet connection.",
            humanizeUiError("provider error: java.net.UnknownHostException: api.github.com", "check for updates"),
        )
        assertEquals(
            "Connection timed out while trying to download update. Try again.",
            humanizeUiError("network request failed: SocketTimeoutException timeout", "download update"),
        )
        assertEquals(
            "Connection was interrupted. Please try again.",
            humanizeUiError("TLS handshake failure: unexpected EOF"),
        )
        assertEquals(
            "Too many requests right now. Wait a moment and try again.",
            humanizeUiError("HTTP 429 Too Many Requests"),
        )
        assertEquals(
            "Music service is temporarily unavailable. Please try again shortly.",
            humanizeUiError("HTTP 503 Service Unavailable"),
        )
        assertEquals(
            "Offline ready: 3/3 songs downloaded",
            humanizeUiError("Offline ready: 3/3 songs downloaded"),
        )
        assertEquals(
            "Removed 2 offline download(s)",
            humanizeUiError("Removed 2 offline download(s)"),
        )
    }

    @Test
    fun resolveResumeCandidateIdsDeduplicatesAndPreservesPriorityOrder() {
        val candidates = resolveResumeCandidateIds(
            currentTrackId = "  ",
            cachedWidgetTrackId = "yt:video:widget1",
            recentFirstId = "yt:video:recent1",
            libraryFirstId = "local:lib1",
        )
        assertEquals(listOf("yt:video:widget1", "yt:video:recent1", "local:lib1"), candidates)

        val deduped = resolveResumeCandidateIds(
            currentTrackId = null,
            cachedWidgetTrackId = "yt:video:recent1",
            recentFirstId = "yt:video:recent1",
            libraryFirstId = "local:lib1",
        )
        assertEquals(listOf("yt:video:recent1", "local:lib1"), deduped)

        val withCurrent = resolveResumeCandidateIds(
            currentTrackId = "yt:video:cur",
            cachedWidgetTrackId = "yt:video:widget1",
            recentFirstId = "yt:video:rec",
            libraryFirstId = "local:lib1",
        )
        assertEquals(listOf("yt:video:cur", "yt:video:widget1", "yt:video:rec", "local:lib1"), withCurrent)
    }

    @Test
    fun reconstructFfiTrackFromWidgetCacheSupportsOnlineSourcesAndRejectsLocal() {
        val ytm = reconstructFfiTrackFromWidgetCache(
            CachedWidgetTrack(
                trackId = "yt:video:2NyIupIueAY",
                title = "Nobody Gets Me",
                artist = "SZA",
                album = "SOS",
                thumbnailUrl = "https://example.com/art.jpg",
                durationMs = 181_000L,
                liked = true,
                lastPositionMs = 10_012L,
                accentArgb = -12345,
            ),
        )
        assertEquals("yt:video:2NyIupIueAY", ytm?.id)
        assertEquals(FfiTrackSource.YOU_TUBE_MUSIC, ytm?.source)
        assertEquals("2NyIupIueAY", ytm?.youtubeVideoId)
        assertEquals("OPUS", ytm?.codec)
        assertEquals(true, ytm?.liked)

        val spotify = reconstructFfiTrackFromWidgetCache(
            CachedWidgetTrack(
                trackId = "spotify:track:abc123",
                title = "Track",
                artist = "Artist",
                album = "Album",
                thumbnailUrl = null,
                durationMs = 200_000L,
                liked = false,
                lastPositionMs = 0L,
                accentArgb = 0,
            ),
        )
        assertEquals(FfiTrackSource.SPOTIFY, spotify?.source)
        assertEquals("spotify:track:abc123", spotify?.spotifyId)

        val subsonic = reconstructFfiTrackFromWidgetCache(
            CachedWidgetTrack(
                trackId = "subsonic:srv:42",
                title = "Server Song",
                artist = "Band",
                album = "Record",
                thumbnailUrl = null,
                durationMs = 240_000L,
                liked = false,
                lastPositionMs = 0L,
                accentArgb = 0,
            ),
        )
        assertEquals(FfiTrackSource.SUBSONIC, subsonic?.source)

        val local = reconstructFfiTrackFromWidgetCache(
            CachedWidgetTrack(
                trackId = "local:123",
                title = "Local Song",
                artist = "Artist",
                album = "Album",
                thumbnailUrl = null,
                durationMs = 180_000L,
                liked = false,
                lastPositionMs = 0L,
                accentArgb = 0,
            ),
        )
        assertEquals(null, local)
    }

    @Test
    fun foregroundActiveNotificationPolicyRespectsBlockedFgsStart() {
        assertTrue(resolveForegroundActiveAfterNotificationUpdate(startInForegroundRequired = true, fgsStartBlocked = false))
        assertFalse(resolveForegroundActiveAfterNotificationUpdate(startInForegroundRequired = true, fgsStartBlocked = true))
        assertFalse(resolveForegroundActiveAfterNotificationUpdate(startInForegroundRequired = false, fgsStartBlocked = false))
    }

    @Test
    fun widgetTransportActionsTargetForegroundServiceDirectly() {
        assertTrue(shouldLaunchWidgetActionViaForegroundService(ACTION_WIDGET_PLAY_PAUSE))
        assertTrue(shouldLaunchWidgetActionViaForegroundService(ACTION_WIDGET_NEXT))
        assertTrue(shouldLaunchWidgetActionViaForegroundService(ACTION_WIDGET_PREV))
        assertFalse(shouldLaunchWidgetActionViaForegroundService(ACTION_WIDGET_LIKE))
        assertFalse(shouldLaunchWidgetActionViaForegroundService(null))
    }

    @Test
    fun refineMaskGridRemovesSpecklesAndDetachedIslandsWhileKeepingMainSubject() {
        val w = 32
        val h = 32
        val raw = FloatArray(w * h)
        for (y in 10..21) {
            for (x in 10..21) {
                raw[y * w + x] = 0.95f
            }
        }
        // Isolated 1px and 2x2 speckles
        raw[2 * w + 2] = 0.95f
        for (y in 4..5) {
            for (x in 26..27) raw[y * w + x] = 0.95f
        }
        // Detached 3x3 island (survives 3x3 opening, filtered by connected-component threshold)
        for (y in 26..28) {
            for (x in 2..4) raw[y * w + x] = 0.95f
        }

        val refined = SubjectCutoutHelper.refineMaskGrid(w, h, raw)
        assertTrue(refined[15 * w + 15] >= 0.90f)
        assertEquals(0f, refined[2 * w + 2], 1e-4f)
        assertEquals(0f, refined[4 * w + 26], 1e-4f)
        assertEquals(0f, refined[27 * w + 3], 1e-4f)
    }

    @Test
    fun computeOutsideDistanceFieldProducesZeroInsideAndMonotonicOutside() {
        val w = 16
        val h = 16
        val alpha = ByteArray(w * h)
        for (y in 6..9) {
            for (x in 6..9) {
                alpha[y * w + x] = 255.toByte()
            }
        }

        val dist = SubjectCutoutHelper.computeOutsideDistanceField(alpha, w, h, maxDist = 8f)
        assertEquals(0f, dist[7 * w + 7], 1e-4f)
        assertEquals(0f, dist[6 * w + 6], 1e-4f)
        assertEquals(1f, dist[6 * w + 5], 1e-4f)
        assertEquals(1.4142f, dist[5 * w + 5], 1e-3f)
        assertTrue(dist[6 * w + 4] > dist[6 * w + 5])
        assertTrue(dist[0] >= 8f)
    }

    @Test
    fun posterParticleAndCutoutEffectEnumsExposeExpectedLabels() {
        assertEquals(15, PosterParticleEffect.entries.size)
        assertEquals("Stars", PosterParticleEffect.STARDUST.label)
        assertEquals("Hearts", PosterParticleEffect.HEARTS.label)
        assertEquals("Embers", PosterParticleEffect.EMBERS.label)
        assertEquals("Bokeh", PosterParticleEffect.AURORA_BOKEH.label)
        assertEquals("Leaks", PosterParticleEffect.LIGHT_LEAKS.label)
        assertEquals("Prism", PosterParticleEffect.PRISM_SHARDS.label)
        assertEquals("Grain", PosterParticleEffect.FILM_GRAIN.label)
        assertEquals("Beams", PosterParticleEffect.NEON_BEAMS.label)
        assertEquals("Confetti", PosterParticleEffect.CONFETTI.label)
        assertEquals("Gallery", PosterParticleEffect.GALLERY_MAT.label)
        assertEquals("35mm Film", PosterParticleEffect.FILM_35MM.label)
        assertEquals("Vinyl", PosterParticleEffect.VINYL_PRESS.label)
        assertEquals("Instant", PosterParticleEffect.INSTANT_MOUNT.label)
        assertEquals("Swiss Grid", PosterParticleEffect.SWISS_GRID.label)
        assertEquals(6, SubjectCutoutEffect.entries.size)
        assertEquals(4, ShareCardStyle.entries.size)
        assertEquals(4, CollageCardVariant.entries.size)
        assertEquals(2, SubjectDetectionMode.entries.size)
        assertTrue(PosterParticleEffect.entries.all { it.label.isNotBlank() })
        assertTrue(SubjectCutoutEffect.entries.all { it.label.isNotBlank() })
        assertTrue(ShareCardStyle.entries.all { it.label.isNotBlank() })
        assertTrue(CollageCardVariant.entries.all { it.label.isNotBlank() })
        assertTrue(SubjectDetectionMode.entries.all { it.label.isNotBlank() })
        assertEquals(PosterParticleEffect.entries.size, PosterParticleEffect.entries.map { it.label }.distinct().size)
        assertEquals(SubjectCutoutEffect.entries.size, SubjectCutoutEffect.entries.map { it.label }.distinct().size)
        assertEquals(ShareCardStyle.entries.size, ShareCardStyle.entries.map { it.label }.distinct().size)
        assertEquals(CollageCardVariant.entries.size, CollageCardVariant.entries.map { it.label }.distinct().size)
        assertEquals(SubjectDetectionMode.entries.size, SubjectDetectionMode.entries.map { it.label }.distinct().size)
    }

    @Test
    fun refineMaskGridFillsInteriorHolesAndPreservesNearbyLimbs() {
        val w = 40
        val h = 40
        val raw = FloatArray(w * h)
        // Main torso/head silhouette 14x16
        for (y in 10..25) {
            for (x in 13..26) {
                raw[y * w + x] = 0.92f
            }
        }
        // Carve enclosed interior hole (e.g. dark patch on jacket)
        for (y in 15..18) {
            for (x in 18..21) {
                raw[y * w + x] = 0.05f
            }
        }
        // Nearby raised hand/limb 2px from torso (5x4 = 20px, within proximity margin)
        for (y in 14..17) {
            for (x in 29..33) {
                raw[y * w + x] = 0.88f
            }
        }
        // Distant isolated 2x2 noise speck in bottom-left corner
        for (y in 36..37) {
            for (x in 2..3) {
                raw[y * w + x] = 0.90f
            }
        }

        val refined = SubjectCutoutHelper.refineMaskGrid(w, h, raw, sensitivity = 0.62f)
        // Interior hole must be filled
        assertTrue(refined[16 * w + 19] >= 0.80f)
        // Nearby hand/limb must be preserved
        assertTrue(refined[15 * w + 31] >= 0.70f)
        // Distant corner noise must be stripped
        assertEquals(0f, refined[36 * w + 2], 1e-4f)
    }

    @Test
    fun offlineSaliencyFallbackExtractsCenteredSubjectOnStudioBackdrop() {
        val w = 64
        val h = 64
        val bgRgb = (0xFF shl 24) or (18 shl 16) or (20 shl 8) or 28
        val fgRgb = (0xFF shl 24) or (235 shl 16) or (168 shl 8) or 132
        val pixels = IntArray(w * h) { bgRgb }
        for (y in 18..48) {
            for (x in 20..44) {
                pixels[y * w + x] = fgRgb
            }
        }

        val mask = SubjectCutoutHelper.extractOfflineSaliencyMask(pixels, w, h, SubjectDetectionMode.FULL_SUBJECT)
        assertTrue(mask != null)
        assertEquals(SubjectCutoutSource.SALIENT_FALLBACK, mask!!.source)
        assertTrue(mask.alpha[32 * w + 32] >= 0.70f)
        assertTrue(mask.alpha[2 * w + 2] <= 0.15f)
    }

    @Test
    fun launchSplashCharRevealProgressStaggersSmoothlyAndClamps() {
        val total = 6
        for (i in 0 until total) {
            assertEquals(0f, computeSplashCharRevealProgress(0f, i, total), 1e-4f)
            assertEquals(0f, computeSplashCharRevealProgress(-0.4f, i, total), 1e-4f)
            assertEquals(1f, computeSplashCharRevealProgress(1f, i, total), 1e-4f)
            assertEquals(1f, computeSplashCharRevealProgress(1.5f, i, total), 1e-4f)
        }
        val midFirst = computeSplashCharRevealProgress(0.25f, 0, total)
        val midSecond = computeSplashCharRevealProgress(0.25f, 1, total)
        val midThird = computeSplashCharRevealProgress(0.25f, 2, total)
        assertTrue(midFirst > midSecond)
        assertTrue(midSecond > midThird)
        assertEquals(1f, computeSplashCharRevealProgress(0f, 0, 0), 1e-4f)
    }

    @Test
    fun launchSplashPostMountHoldDelayMaintainsTargetAndIdleFloor() {
        assertEquals(570L, computePostMountHoldDelayMs(80L))
        assertEquals(LaunchSplashTimings.POST_MOUNT_IDLE_MIN_MS, computePostMountHoldDelayMs(500L))
        assertEquals(LaunchSplashTimings.POST_MOUNT_IDLE_MIN_MS, computePostMountHoldDelayMs(1500L))
        assertEquals(LaunchSplashTimings.SHOWCASE_HOLD_MIN_MS, computePostMountHoldDelayMs(-25L))
    }

    @Test
    fun sharePreviewAudioGainMatchesLocalVolumeAndNegativeEqPreamp() {
        assertEquals(1.0f, computeSharePreviewAudioGain(1.0f, eqEnabled = false, eqPreampDb = -5.5f), 1e-4f)
        assertEquals(0.53088f, computeSharePreviewAudioGain(1.0f, eqEnabled = true, eqPreampDb = -5.5f), 1e-3f)
        assertEquals(0.3007f, computeSharePreviewAudioGain(0.6f, eqEnabled = true, eqPreampDb = -6.0f), 1e-2f)
        assertEquals(1.0f, computeSharePreviewAudioGain(1.0f, eqEnabled = true, eqPreampDb = 3.0f), 1e-4f)
        assertEquals(1.0f, computeSharePreviewAudioGain(Float.NaN, eqEnabled = false, eqPreampDb = 0f), 1e-4f)
    }
}
