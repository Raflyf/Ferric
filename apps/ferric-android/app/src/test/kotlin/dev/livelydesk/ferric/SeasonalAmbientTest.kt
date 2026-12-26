package dev.livelydesk.ferric

import dev.livelydesk.ferric.ui.components.ambientEffectLabel
import dev.livelydesk.ferric.ui.components.effectiveAmbientEffect
import dev.livelydesk.ferric.ui.components.formatSeasonalPreviewSubtitle
import dev.livelydesk.ferric.ui.components.resolveSeasonalAmbientEffect
import org.junit.Assert.assertEquals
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
}
