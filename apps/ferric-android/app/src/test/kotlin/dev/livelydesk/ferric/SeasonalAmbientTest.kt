package dev.livelydesk.ferric

import dev.livelydesk.ferric.core.humanizeUiError
import dev.livelydesk.ferric.ui.components.SeasonalLedgeRegistry
import dev.livelydesk.ferric.ui.components.ambientEffectLabel
import dev.livelydesk.ferric.ui.components.effectiveAmbientEffect
import dev.livelydesk.ferric.ui.components.formatSeasonalPreviewSubtitle
import dev.livelydesk.ferric.ui.components.ledgeSurfaceY
import dev.livelydesk.ferric.ui.components.resolveSeasonalAmbientEffect
import dev.livelydesk.ferric.ui.components.seasonalEdgeTaper
import dev.livelydesk.ferric.ui.screens.computeSocialPublishedPlaylistId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeasonalAmbientTest {
    @Test
    fun seasonalMappingMatchesRustCore() {
        for (m in listOf(12, 1, 2)) {
            assertEquals("snow", resolveSeasonalAmbientEffect(m))
        }
        for (m in listOf(3, 4, 5)) {
            assertEquals("sakura", resolveSeasonalAmbientEffect(m))
        }
        for (m in listOf(6, 7, 8)) {
            assertEquals("shooting_stars", resolveSeasonalAmbientEffect(m))
        }
        for (m in listOf(9, 10, 11)) {
            assertEquals("autumn_maple", resolveSeasonalAmbientEffect(m))
        }
    }

    @Test
    fun manualOverrideAndOffTakePrecedenceOverAutoSeason() {
        assertEquals("off", effectiveAmbientEffect("off", month1To12 = 12))
        assertEquals("fireflies", effectiveAmbientEffect("fireflies", month1To12 = 1))
        assertEquals("rain", effectiveAmbientEffect("rain", month1To12 = 4))
        assertEquals("bokeh", effectiveAmbientEffect("bokeh", month1To12 = 10))
        assertEquals("snow", effectiveAmbientEffect("auto", month1To12 = 12))
        assertEquals("sakura", effectiveAmbientEffect(null, month1To12 = 4))
        assertEquals("autumn_maple", effectiveAmbientEffect("unknown_fx", month1To12 = 10))
        assertEquals("Sakura Petals", ambientEffectLabel("sakura"))
    }

    @Test
    fun previewSubtitleFormattingHandlesPercentSignSafely() {
        assertEquals(
            "Auto · Snowfall · 65% · 1.0x",
            formatSeasonalPreviewSubtitle("Auto · Snowfall", 0.65f, 1.0f),
        )
        assertEquals(
            "100% Snow · 100% · 1.8x",
            formatSeasonalPreviewSubtitle("100% Snow", 1.4f, 2.5f),
        )
    }

    @Test
    fun snowLedgeEdgeTaperIsFiniteAcrossAllBinsIncludingEndPoint() {
        for (b in 0 until 24) {
            val u = b.toFloat() / 23f
            val snowTaper = seasonalEdgeTaper(u, 0.28f)
            val meteorFade = seasonalEdgeTaper(u, 0.75f)
            assertTrue("snowTaper NaN/Inf at b=$b (u=$u)", snowTaper.isFinite() && snowTaper >= 0f)
            assertTrue("meteorFade NaN/Inf at b=$b (u=$u)", meteorFade.isFinite() && meteorFade >= 0f)
        }
        assertEquals(0f, seasonalEdgeTaper(1.0f, 0.28f), 1e-6f)
        assertEquals(0f, seasonalEdgeTaper(0.0f, 0.28f), 1e-6f)
    }

    @Test
    fun ledgeSurfaceYFollowsRoundedPillAndCircularArcs() {
        // Full pill (width 240, height 48, corner radius 24): flat middle, symmetric curved shoulders
        assertEquals(100f, ledgeSurfaceY(120f, 0f, 240f, 100f, 24f), 1e-4f)
        val leftShoulder = ledgeSurfaceY(8f, 0f, 240f, 100f, 24f)
        val rightShoulder = ledgeSurfaceY(232f, 0f, 240f, 100f, 24f)
        assertTrue("shoulder must curve down below top", leftShoulder > 105f && leftShoulder < 112f)
        assertEquals(leftShoulder, rightShoulder, 1e-4f)

        // Collapsed circular dock button (width 58, height 58, corner radius 29): hugs dome cleanly
        assertEquals(500f, ledgeSurfaceY(29f, 0f, 58f, 500f, 29f), 1e-4f)
        val circleEdge = ledgeSurfaceY(10f, 0f, 58f, 500f, 29f)
        assertTrue("circle arc must stay finite and curve below apex", circleEdge.isFinite() && circleEdge > 506f && circleEdge < 512f)
    }

    @Test
    fun hiddenOrDisallowedLedgesClearImmediatelyWithoutGhosting() {
        val reg = SeasonalLedgeRegistry()
        val sheetOwnerA = Any()
        val sheetOwnerB = Any()
        var sheetOffsetY = 0f
        var sheetAlpha = 1f

        reg.updateBounds(
            id = "sheet_card",
            leftRootPx = 20f,
            topRootPx = 420f,
            rightRootPx = 1060f,
            heightRootPx = 1500f,
            cornerRadiusPx = 84f,
            isVisible = true,
            yOffsetProvider = { sheetOffsetY },
            alphaProvider = { sheetAlpha },
            ownerToken = sheetOwnerA,
        )
        reg.stepAmbientBuildup(dt = 0.25f, allowedLedgeIds = setOf("sheet_card"))
        val sheet = reg.ledges.first { it.id == "sheet_card" }
        assertTrue(sheet.visible && sheet.effectiveAlpha() > 0.5f)

        // Closing animation rides offsetY down and fades alpha via alphaProvider
        sheetOffsetY = 900f
        sheetAlpha = 0.25f
        assertEquals(1320f, sheet.effectiveTopRootPx(), 1e-4f)
        assertTrue(sheet.effectiveAlpha() <= 0.25f + 1e-4f)

        // Dragging mini-player horizontally & vertically shifts effective bounds in lockstep
        var miniDragX = 0f
        var miniDragY = 0f
        reg.updateBounds(
            id = "mini_player",
            leftRootPx = 40f,
            topRootPx = 1800f,
            rightRootPx = 1040f,
            heightRootPx = 160f,
            cornerRadiusPx = 80f,
            isVisible = true,
            xOffsetProvider = { miniDragX },
            yOffsetProvider = { miniDragY },
            ownerToken = Any(),
        )
        val mini = reg.ledges.first { it.id == "mini_player" }
        miniDragX = -48f
        miniDragY = 72f
        assertEquals(-8f, mini.effectiveLeftRootPx(), 1e-4f)
        assertEquals(992f, mini.effectiveRightRootPx(), 1e-4f)
        assertEquals(1872f, mini.effectiveTopRootPx(), 1e-4f)

        // Disposal clears visAlpha immediately (no teleport back to rest topRootPx)
        reg.setHidden("sheet_card", sheetOwnerA)
        assertFalse(sheet.visible)
        assertEquals(0f, sheet.visAlpha, 1e-6f)
        assertEquals(0f, sheet.effectiveAlpha(), 1e-6f)

        // Switching tabs clears disallowed home_recent_pill immediately on first step
        reg.updateBounds(
            id = "home_recent_pill",
            leftRootPx = 40f,
            topRootPx = 220f,
            rightRootPx = 760f,
            heightRootPx = 120f,
            cornerRadiusPx = 60f,
            isVisible = true,
            ownerToken = Any(),
        )
        reg.stepAmbientBuildup(dt = 0.25f, allowedLedgeIds = setOf("home_recent_pill"))
        val homePill = reg.ledges.first { it.id == "home_recent_pill" }
        assertTrue(homePill.visAlpha > 0.5f)
        reg.stepAmbientBuildup(dt = 0.016f, allowedLedgeIds = setOf("mini_player", "nav_pill"))
        assertEquals(0f, homePill.visAlpha, 1e-6f)

        // Newer stacked sheet owner cannot be hidden by an older sheet's late onDispose
        reg.updateBounds(
            id = "sheet_card",
            leftRootPx = 20f,
            topRootPx = 460f,
            rightRootPx = 1060f,
            heightRootPx = 1400f,
            cornerRadiusPx = 84f,
            isVisible = true,
            ownerToken = sheetOwnerB,
        )
        reg.setHidden("sheet_card", sheetOwnerA)
        assertTrue("newer sheet owner must remain visible", sheet.visible)
    }

    @Test
    fun humanizeUiErrorStripsUniffiReasonAndControllerPrefixes() {
        assertEquals(
            "Too many requests right now. Wait a moment and try again.",
            humanizeUiError("reason=Too many requests right now. Wait a moment and try again."),
        )
        assertEquals(
            "Invalid Spotify user ID or profile link (expected open.spotify.com/user/<id>)",
            humanizeUiError("reason=controller state error: Invalid Spotify user ID or profile link (expected open.spotify.com/user/<id>)"),
        )
    }

    @Test
    fun socialPublishedPlaylistHashMatchesEdgeFunctionFormat() {
        val hash = computeSocialPublishedPlaylistId("spotify:rafly123", "sp:pl:abc", "Night Drive")
        assertTrue(hash != null && hash.matches(Regex("^fpl_[0-9a-f]{16}$")))
        assertEquals(hash, computeSocialPublishedPlaylistId("spotify:rafly123", "sp:pl:abc", "Renamed"))
        assertNull(computeSocialPublishedPlaylistId("", "sp:pl:abc", "Night Drive"))
    }

    @Test
    fun parseSpotifyTokenExpiryExtractsTimestampSafely() {
        val raw = """"{\"accessToken\":\"abc12345678901234567890\",\"accessTokenExpirationTimestampMs\":1798529999000,\"isAnonymous\":false}""""
        assertEquals(
            1798529999000L,
            dev.livelydesk.ferric.auth.LoginHostAllowlist.parseAccessTokenExpiryMsFromJson(raw),
        )
        assertEquals(
            0L,
            dev.livelydesk.ferric.auth.LoginHostAllowlist.parseAccessTokenExpiryMsFromJson("null"),
        )
    }

    @Test
    fun backgroundLedgeStaysActiveAlongsideOpenSheet() {
        val reg = SeasonalLedgeRegistry()
        reg.updateBounds("home_recent_pill", 40f, 220f, 760f, 120f, 60f, true, ownerToken = Any())
        reg.updateBounds("sheet_card", 20f, 620f, 1060f, 1400f, 84f, true, ownerToken = Any())
        reg.stepAmbientBuildup(dt = 0.3f, allowedLedgeIds = setOf("home_recent_pill", "mini_player", "nav_pill", "sheet_card"))
        val home = reg.ledges.first { it.id == "home_recent_pill" }
        val sheet = reg.ledges.first { it.id == "sheet_card" }
        assertTrue("background pill must retain snowdrift when sheet opens", home.visAlpha > 0.5f)
        assertTrue("open sheet must also accumulate snowdrift", sheet.visAlpha > 0.5f)
    }
}
