package dev.livelydesk.ferric

import dev.livelydesk.ferric.ui.components.ambientEffectLabel
import dev.livelydesk.ferric.ui.components.effectiveAmbientEffect
import dev.livelydesk.ferric.ui.components.formatSeasonalPreviewSubtitle
import dev.livelydesk.ferric.ui.components.ledgeSurfaceY
import dev.livelydesk.ferric.ui.components.resolveSeasonalAmbientEffect
import dev.livelydesk.ferric.ui.components.seasonalEdgeTaper
import dev.livelydesk.ferric.ui.screens.computeSocialPublishedPlaylistId
import org.junit.Assert.assertEquals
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
    fun socialPublishedPlaylistHashMatchesEdgeFunctionFormat() {
        val hash = computeSocialPublishedPlaylistId("spotify:rafly123", "sp:pl:abc", "Night Drive")
        assertTrue(hash != null && hash.matches(Regex("^fpl_[0-9a-f]{16}$")))
        assertEquals(hash, computeSocialPublishedPlaylistId("spotify:rafly123", "sp:pl:abc", "Renamed"))
        assertNull(computeSocialPublishedPlaylistId("", "sp:pl:abc", "Night Drive"))
    }
}
