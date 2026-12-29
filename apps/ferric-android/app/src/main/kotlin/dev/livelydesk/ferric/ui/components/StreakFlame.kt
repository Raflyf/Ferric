package dev.livelydesk.ferric.ui.components

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.livelydesk.ferric.ui.theme.FerricPageEasing
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.ui.theme.ferricPressableScale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 6-tier evolving flame progression synchronized 1:1 with Ferric Desktop.
 * Streak days come strictly from qualified music playback (`play_history`), never bare app opens.
 * Locked higher tiers stay hidden as mystery milestones until actually earned.
 */
enum class StreakFlameTier(
    val tierIndex: Int,
    val minDays: Int,
    val title: String,
    val subtitle: String,
    val tipColor: Color,
    val midColor: Color,
    val baseColor: Color,
    val coreTopColor: Color,
    val coreBottomColor: Color,
    val glowColor: Color,
    val sparkCount: Int,
) {
    DORMANT(
        tierIndex = 0,
        minDays = 0,
        title = "Unlit Ember",
        subtitle = "Play a song for 30s+ to light Day 1",
        tipColor = Color(0xFFB4BAC6),
        midColor = Color(0xFF7B8291),
        baseColor = Color(0xFF474E5D),
        coreTopColor = Color(0xFFDDE2EC),
        coreBottomColor = Color(0xFF8C94A5),
        glowColor = Color(0xFF64748B),
        sparkCount = 0,
    ),
    SPARK(
        tierIndex = 1,
        minDays = 1,
        title = "Ember Spark",
        subtitle = "Day 1+ · Molten amber-gold flame",
        tipColor = Color(0xFFFFDC57),
        midColor = Color(0xFFFF751A),
        baseColor = Color(0xFFC22408),
        coreTopColor = Color(0xFFFFFCE0),
        coreBottomColor = Color(0xFFFFBA42),
        glowColor = Color(0xFFFF701F),
        sparkCount = 4,
    ),
    BLAZE(
        tierIndex = 2,
        minDays = 10,
        title = "Solar Blaze",
        subtitle = "Day 10+ · Roaring twin-plume solar flare",
        tipColor = Color(0xFFFFE66B),
        midColor = Color(0xFFFF5214),
        baseColor = Color(0xFFC70D29),
        coreTopColor = Color(0xFFFFFFFF),
        coreBottomColor = Color(0xFFFFA938),
        glowColor = Color(0xFFFF421F),
        sparkCount = 5,
    ),
    PLASMA(
        tierIndex = 3,
        minDays = 50,
        title = "Cobalt Plasma",
        subtitle = "Day 50+ · High-voltage sapphire plasma",
        tipColor = Color(0xFF9EF5FF),
        midColor = Color(0xFF24A3FF),
        baseColor = Color(0xFF1438DB),
        coreTopColor = Color(0xFFFFFFFF),
        coreBottomColor = Color(0xFF7DD3FC),
        glowColor = Color(0xFF2EADFF),
        sparkCount = 6,
    ),
    NOVA(
        tierIndex = 4,
        minDays = 100,
        title = "Amethyst Nova",
        subtitle = "Day 100+ · Royal ultraviolet starfire",
        tipColor = Color(0xFFF5B8FF),
        midColor = Color(0xFFC747FA),
        baseColor = Color(0xFF5C14C7),
        coreTopColor = Color(0xFFFFFFFF),
        coreBottomColor = Color(0xFFF0ABFC),
        glowColor = Color(0xFFB857FF),
        sparkCount = 7,
    ),
    AURORA(
        tierIndex = 5,
        minDays = 500,
        title = "Aurora Sovereign",
        subtitle = "Day 500+ · Ethereal emerald aurora flame",
        tipColor = Color(0xFF8FFFDB),
        midColor = Color(0xFF14D694),
        baseColor = Color(0xFF036157),
        coreTopColor = Color(0xFFFFFFFF),
        coreBottomColor = Color(0xFF6EE7B7),
        glowColor = Color(0xFF1AD19E),
        sparkCount = 8,
    ),
    PRISM(
        tierIndex = 6,
        minDays = 1000,
        title = "Eternal Prism",
        subtitle = "Day 1000+ · Celestial diamond-prism fire",
        tipColor = Color(0xFFFFFFFF),
        midColor = Color(0xFFFDE047),
        baseColor = Color(0xFFEC4899),
        coreTopColor = Color(0xFFFFFFFF),
        coreBottomColor = Color(0xFFA5F3FC),
        glowColor = Color(0xFFF472B6),
        sparkCount = 10,
    ),
}

val STREAK_MILESTONE_DAYS = listOf(1, 10, 50, 100, 500, 1000)

fun streakTierFor(days: Int): StreakFlameTier = when {
    days >= 1000 -> StreakFlameTier.PRISM
    days >= 500 -> StreakFlameTier.AURORA
    days >= 100 -> StreakFlameTier.NOVA
    days >= 50 -> StreakFlameTier.PLASMA
    days >= 10 -> StreakFlameTier.BLAZE
    days >= 1 -> StreakFlameTier.SPARK
    else -> StreakFlameTier.DORMANT
}

fun nextStreakMilestone(days: Int): Int? = STREAK_MILESTONE_DAYS.firstOrNull { it > days }

fun isMajorStreakMilestone(days: Int): Boolean = days in STREAK_MILESTONE_DAYS

private fun streakTierInkColor(tier: StreakFlameTier, isLight: Boolean): Color {
    if (!isLight) return tier.midColor
    return when (tier) {
        StreakFlameTier.DORMANT -> Color(0xFF475569)
        StreakFlameTier.SPARK -> Color(0xFFA43800)
        StreakFlameTier.BLAZE -> Color(0xFFA81B00)
        StreakFlameTier.PLASMA -> Color(0xFF0B5DB8)
        StreakFlameTier.NOVA -> Color(0xFF7C1FA8)
        StreakFlameTier.AURORA -> Color(0xFF056446)
        StreakFlameTier.PRISM -> Color(0xFF854B00)
    }
}

private fun lerpColor(a: Color, b: Color, t: Float): Color {
    val f = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * f,
        green = a.green + (b.green - a.green) * f,
        blue = a.blue + (b.blue - a.blue) * f,
        alpha = a.alpha + (b.alpha - a.alpha) * f,
    )
}

/**
 * Full-HD C-infinity smooth roaring multi-lick streak flame shader (API 33+ AGSL), synchronized
 * 1:1 with Ferric Desktop's DX11 Makepad shader: living upward-racing flame waves, 3 razor-sharp
 * concentric glowing flame layers, crisp gleaming 4-point starlight flares, and rising micro-embers.
 */
private const val VOLUMETRIC_STREAK_FLAME_AGSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float iTier;
uniform float iBurst;
uniform float iMini;

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / max(k, 0.0001), 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

float smax(float a, float b, float k) {
    return -smin(-a, -b, k);
}

float sdFlameLick(
    float2 p,
    float baseX,
    float baseY,
    float height,
    float maxR,
    float lean,
    float sCurl,
    float rippleAmp,
    float t,
    float phase
) {
    float hSafe = max(height, 0.05);
    float u = clamp((p.y - baseY) / hSafe, 0.0, 1.0);
    float uS = clamp(u, 0.0001, 0.9999);
    float waveSpine = rippleAmp * sin(u * 7.8 - t * 6.0 + phase) * pow(uS, 1.15);
    float waveEdge = rippleAmp * 0.78 * sin(u * 10.8 - t * 7.0 + phase * 1.7 + p.x * 3.0) * sin(u * 3.14159265);
    float spineX = baseX + lean * pow(uS, 1.45) + sCurl * sin(u * 3.45) * u + waveSpine;
    float wEnv = max(maxR * sin(pow(uS, 0.56) * 3.14159265) * (1.0 - 0.14 * u) + waveEdge, 0.004);
    float dSpine = (lean * 1.45 * pow(max(u, 0.01), 0.45)
        + sCurl * (sin(u * 3.45) + u * 3.45 * cos(u * 3.45))) / hSafe;
    float slopeCorr = 1.0 / sqrt(1.0 + 0.32 * dSpine * dSpine);
    float dSide = (abs(p.x - spineX) - wEnv) * slopeCorr;
    float dBelow = length(float2(p.x - baseX, p.y - baseY)) - 0.01;
    float d = mix(dSide, dBelow, step(p.y, baseY));
    float dBottom = length(float2(p.x - baseX, p.y - (baseY + maxR * 0.80))) - maxR * 0.94;
    d = smin(d, dBottom, 0.065);
    d = smax(d, (p.y - (baseY + hSafe)) * 0.92, 0.020);
    d = smax(d, baseY - maxR * 0.14 - p.y, 0.030);
    return d;
}

float gleamStar(float2 p, float cx, float cy, float sr) {
    float dx = abs(p.x - cx);
    float dy = abs(p.y - cy);
    float sSafe = max(sr, 0.006);
    float rEu = sqrt(dx * dx + dy * dy);
    float ny = dy / (sSafe * 0.095);
    float nx = dx / (sSafe * 0.095);
    float nc = rEu / (sSafe * 0.24);
    float rayH = exp(-(ny * ny)) * (1.0 - smoothstep(0.0, sSafe, dx));
    float rayV = exp(-(nx * nx)) * (1.0 - smoothstep(0.0, sSafe, dy));
    float coreGl = exp(-(nc * nc));
    return clamp(max(max(rayH, rayV) * 0.84, coreGl), 0.0, 1.0);
}

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0));
    float minD = min(res.x, res.y);
    float2 uv = fragCoord / res;
    float2 pRaw = (uv - 0.5) * 2.0 * (res / minD);
    float edgeFade = 1.0 - smoothstep(0.76, 0.99, max(abs(pRaw.x), abs(pRaw.y)));
    if (edgeFade <= 0.001) {
        return half4(0.0);
    }

    float t = iTime;
    float tr = iTier;
    float b = clamp(iBurst, 0.0, 1.0);
    float lit = step(0.5, tr);
    float tLive = t * lit;
    float scaleF = mix(1.0, 0.82, iMini);
    float2 p = float2(pRaw.x, -pRaw.y) * scaleF;
    float aa = (2.0 * scaleF) / minD;

    float sw1 = sin(tLive * 3.0) * lit;
    float sw2 = sin(tLive * 5.0 + 0.9) * lit;
    float sw3 = cos(tLive * 4.0 + 1.7) * lit;
    float pulse = (0.5 + 0.5 * sin(tLive * 3.5)) * lit;
    float rip = lit;

    float3 coreC = float3(0.88, 0.91, 0.96);
    float3 mtC   = float3(0.72, 0.76, 0.82);
    float3 mbC   = float3(0.48, 0.52, 0.59);
    float3 otC   = float3(0.42, 0.46, 0.54);
    float3 obC   = float3(0.22, 0.25, 0.32);
    float3 glowC = float3(0.40, 0.44, 0.54);

    if (tr >= 0.5 && tr < 1.5) {
        coreC = float3(1.00, 0.99, 0.88);
        mtC   = float3(1.00, 0.86, 0.24);
        mbC   = float3(1.00, 0.44, 0.08);
        otC   = float3(1.00, 0.30, 0.06);
        obC   = float3(0.76, 0.09, 0.04);
        glowC = float3(1.00, 0.46, 0.10);
    } else if (tr >= 1.5 && tr < 2.5) {
        coreC = float3(1.00, 1.00, 0.94);
        mtC   = float3(1.00, 0.92, 0.34);
        mbC   = float3(1.00, 0.34, 0.08);
        otC   = float3(1.00, 0.16, 0.14);
        obC   = float3(0.66, 0.03, 0.16);
        glowC = float3(1.00, 0.28, 0.12);
    } else if (tr >= 2.5 && tr < 3.5) {
        coreC = float3(0.95, 1.00, 1.00);
        mtC   = float3(0.54, 0.97, 1.00);
        mbC   = float3(0.12, 0.60, 1.00);
        otC   = float3(0.10, 0.44, 1.00);
        obC   = float3(0.05, 0.14, 0.74);
        glowC = float3(0.18, 0.70, 1.00);
    } else if (tr >= 3.5 && tr < 4.5) {
        coreC = float3(1.00, 0.97, 1.00);
        mtC   = float3(0.96, 0.68, 1.00);
        mbC   = float3(0.78, 0.26, 0.98);
        otC   = float3(0.62, 0.14, 0.96);
        obC   = float3(0.28, 0.05, 0.68);
        glowC = float3(0.76, 0.34, 1.00);
    } else if (tr >= 4.5 && tr < 5.5) {
        coreC = float3(0.94, 1.00, 0.98);
        mtC   = float3(0.54, 1.00, 0.84);
        mbC   = float3(0.08, 0.82, 0.56);
        otC   = float3(0.04, 0.66, 0.48);
        obC   = float3(0.01, 0.28, 0.30);
        glowC = float3(0.10, 0.86, 0.62);
    } else if (tr >= 5.5) {
        float sh1 = 0.5 + 0.5 * sin(tLive * 2.0 + p.y * 2.4 + p.x * 1.2);
        float sh2 = 0.5 + 0.5 * sin(tLive * 2.0 - p.x * 2.2 + 2.094);
        coreC = float3(1.00, 1.00, 1.00);
        mtC   = mix(float3(0.68, 0.97, 1.00), float3(0.98, 0.82, 1.00), sh1 * 0.45);
        mbC   = mix(float3(1.00, 0.84, 0.38), float3(0.46, 0.92, 1.00), sh2 * 0.45);
        otC   = mix(float3(0.96, 0.36, 0.76), float3(0.66, 0.40, 1.00), sh1 * 0.45);
        obC   = mix(float3(0.44, 0.20, 0.96), float3(0.92, 0.22, 0.60), sh2 * 0.45);
        glowC = mix(float3(0.48, 0.82, 1.00), float3(1.00, 0.44, 0.80), sh2);
    }

    float hB = 1.0 + 0.055 * pulse + 0.11 * b;
    float dMain = sdFlameLick(
        p, 0.02, -0.58, 1.32 * hB, 0.40,
        0.04 + 0.075 * sw1, 0.16 + 0.048 * sw2, 0.042 * rip, tLive, 0.0
    );
    float dLeft = sdFlameLick(
        p, -0.10, -0.54, 0.82 * hB, 0.24,
        -0.24 - 0.052 * sw2, -0.10 + 0.025 * sw3, 0.036 * rip, tLive, 1.6
    );
    float dOuter = smin(dMain, dLeft, 0.095);

    if (tr >= 1.5) {
        float dRight = sdFlameLick(
            p, 0.14, -0.52, 0.80 * hB, 0.22,
            0.26 + 0.052 * sw1, 0.10 - 0.025 * sw3, 0.034 * rip, tLive, 2.9
        );
        dOuter = smin(dOuter, dRight, 0.090);
    }
    if (tr >= 2.5) {
        float dSpear = sdFlameLick(
            p, -0.08, -0.32, 0.84 * hB, 0.15,
            -0.28 - 0.045 * sw1, -0.06 + 0.02 * sw2, 0.030 * rip, tLive, 4.1
        );
        dOuter = smin(dOuter, dSpear, 0.085);
    }
    if (tr >= 4.5) {
        float dWing = sdFlameLick(
            p, 0.10, -0.28, 0.86 * hB, 0.14,
            0.30 + 0.045 * sw2, 0.08 - 0.02 * sw1, 0.030 * rip, tLive, 5.2
        );
        dOuter = smin(dOuter, dWing, 0.085);
    }

    float dMidM = sdFlameLick(
        p, 0.00, -0.55, 0.96 * hB, 0.28,
        0.02 + 0.055 * sw2, 0.08 + 0.03 * sw3, 0.032 * rip, tLive, 0.7
    );
    float dMidL = sdFlameLick(
        p, -0.06, -0.52, 0.56 * hB, 0.16,
        -0.15 - 0.032 * sw1, -0.05, 0.024 * rip, tLive, 2.2
    );
    float dMid = smin(dMidM, dMidL, 0.075);

    float dCore = sdFlameLick(
        p, 0.00, -0.54, 0.62 * hB, 0.17,
        0.01 + 0.040 * sw3, 0.03 + 0.02 * sw1, 0.022 * rip, tLive, 1.3
    );

    float mOuter = clamp(0.5 - dOuter / aa, 0.0, 1.0) * edgeFade;
    float mMid = clamp(0.5 - dMid / (aa * 2.1), 0.0, 1.0) * mOuter;
    float mCore = clamp(0.5 - dCore / (aa * 1.9), 0.0, 1.0) * mOuter;

    float gy = clamp((p.y + 0.62) / 1.32, 0.0, 1.0);
    float bevel = smoothstep(0.0, 0.20, -dOuter);
    float rv = (dOuter + 0.022) / 0.030;
    float rimBand = exp(-(rv * rv));
    float rimDir = clamp(0.60 - p.x * 0.45 + p.y * 0.35, 0.0, 1.0);
    float rim = rimBand * rimDir;

    float3 outerCol = mix(obC, otC, gy) * (0.84 + 0.22 * bevel)
        + mix(mtC, coreC, 0.45) * rim * 0.48;

    float gyM = clamp((p.y + 0.58) / 0.96, 0.0, 1.0);
    float midBevel = smoothstep(0.0, 0.15, -dMid);
    float3 midCol = mix(mbC, mtC, gyM) * (0.90 + 0.15 * midBevel);

    float gyC = clamp((p.y + 0.56) / 0.62, 0.0, 1.0);
    float3 coreCol = mix(mix(mtC, coreC, 0.72), coreC, gyC);

    float3 col = mix(outerCol, midCol, mMid * 0.94);
    col = mix(col, coreCol, mCore * 0.96);

    float sxN = (p.x + 0.11) / 0.14;
    float syN = (p.y + 0.14 - sin(tLive * 2.0) * 0.05) / 0.30;
    float spec = exp(-(sxN * sxN + syN * syN) * 2.6) * (0.22 + 0.14 * b) * mOuter;
    col = clamp(col + coreC * spec, 0.0, 1.0);

    float haloD = length(float2(p.x * 1.04, (p.y + 0.06) * 0.94));
    float halo = exp(-(haloD * haloD) * (3.8 - 0.7 * b)) * (0.46 * lit + 0.08 + 0.34 * b) * edgeFade;
    float3 addRgb = glowC * halo * (1.0 - mOuter * 0.65);

    if (lit > 0.5 && iMini < 0.5) {
        float tw1 = 0.74 + 0.26 * sin(tLive * 3.0);
        float tw2 = 0.74 + 0.26 * sin(tLive * 3.5 + 1.9);
        float tw3 = 0.74 + 0.26 * sin(tLive * 2.5 + 3.8);
        float sp = gleamStar(p, -0.48, 0.42 + 0.04 * sin(tLive * 2.0), 0.14 * tw1);
        sp = max(sp, gleamStar(p, 0.44, 0.52 + 0.04 * cos(tLive * 2.0), 0.12 * tw2));
        sp = max(sp, gleamStar(p, 0.50, -0.06 + 0.03 * sin(tLive * 2.5), 0.095 * tw3));
        if (tr >= 3.5) {
            float tw4 = 0.74 + 0.26 * sin(tLive * 4.0 + 4.7);
            float tw5 = 0.74 + 0.26 * sin(tLive * 3.0 + 0.8);
            sp = max(sp, gleamStar(p, -0.56, -0.08 + 0.03 * cos(tLive * 1.5), 0.11 * tw4));
            sp = max(sp, gleamStar(p, 0.04, 0.82 + 0.03 * sin(tLive * 2.0), 0.13 * tw5));
        }
        addRgb += mix(mtC, coreC, 0.75) * sp * (0.95 + 0.25 * b) * edgeFade;

        for (int k = 0; k < 3; k++) {
            float fk = float(k);
            float rawP = tLive * 0.4774648 + fk * 0.3333;
            float life = rawP - floor(rawP);
            float spX = sin(fk * 2.5 + tLive * 1.5) * (0.24 + 0.14 * life) + 0.04 * sw1;
            float spY = 0.08 + life * 0.78;
            float spD = length(p - float2(spX, spY));
            float spR = 0.024 * (1.0 - life * 0.60);
            float rn = spD / max(spR, 0.005);
            float spVis = sin(life * 3.14159265) * exp(-(rn * rn) * 1.8);
            addRgb += mix(mtC, coreC, 0.55) * spVis * 0.85 * edgeFade;
        }
    }

    float3 addF = addRgb * edgeFade;
    float maxAdd = max(addF.r, max(addF.g, addF.b));
    float outA = clamp(max(mOuter, maxAdd * 0.92), 0.0, 1.0);
    float3 pmRgb = min(col * mOuter + addF, float3(outA));
    return half4(clamp(pmRgb, 0.0, 1.0), outA);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object StreakFlameAgslApi33Bridge {
    /**
     * Returns an opaque `(RuntimeShader, ShaderBrush)` pair typed as `Pair<Any, ShaderBrush>` so
     * API 28-32 ART verifiers never see `android.graphics.RuntimeShader` in Compose lambda/method
     * descriptors, and reuses the single `ShaderBrush` across animation frames (0 per-frame allocs).
     */
    @androidx.annotation.DoNotInline
    fun createShaderAndBrush(): Pair<Any, ShaderBrush>? = runCatching {
        val shader = android.graphics.RuntimeShader(VOLUMETRIC_STREAK_FLAME_AGSL)
        shader as Any to ShaderBrush(shader)
    }.getOrNull()

    @androidx.annotation.DoNotInline
    fun drawFlame(
        scope: DrawScope,
        shaderObj: Any,
        brush: ShaderBrush,
        timeSec: Float,
        tierIndex: Int,
        burst: Float,
        isMini: Boolean,
    ) {
        val shader = shaderObj as? android.graphics.RuntimeShader ?: return
        shader.setFloatUniform("iResolution", scope.size.width, scope.size.height)
        shader.setFloatUniform("iTime", timeSec)
        shader.setFloatUniform("iTier", tierIndex.toFloat())
        shader.setFloatUniform("iBurst", burst)
        shader.setFloatUniform("iMini", if (isMini) 1f else 0f)
        scope.drawRect(brush = brush)
    }
}

/**
 * Luxury animated volumetric streak flame:
 * - API 33+: Real-time 4-octave FBM AGSL RuntimeShader (zero per-frame GC allocations, 1:1 Desktop parity).
 * - API 28-32: Multi-layered organic Canvas flame fallback.
 * - Lifecycle-aware: automatically pauses frame clock while app is backgrounded (0% idle CPU/GPU).
 */
@Composable
fun AnimatedStreakFlame(
    streakDays: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    burstTrigger: Int = 0,
    animated: Boolean = true,
) {
    val tier = streakTierFor(streakDays)
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> isResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isLit = streakDays > 0 && animated && isResumed
    // Keep State<Float> deferred so reading it happens strictly inside Canvas draw phase
    // (0 recompositions/sec even when multiple flames animate simultaneously at 120 Hz).
    val phaseState: androidx.compose.runtime.State<Float>? = if (isLit) {
        val infinite = rememberInfiniteTransition(label = "streak_flame")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 62.83185f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = 62_832,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "flame_phase",
        )
    } else {
        null
    }

    val burst = remember { Animatable(0f) }
    LaunchedEffect(burstTrigger) {
        if (burstTrigger > 0) {
            burst.snapTo(1f)
            burst.animateTo(0f, tween(durationMillis = 560, easing = FastOutSlowInEasing))
        }
    }

    val agslHolder = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            StreakFlameAgslApi33Bridge.createShaderAndBrush()
        } else {
            null
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslHolder != null) {
        val (shaderObj, shaderBrush) = agslHolder
        val isMini = size <= 36.dp
        Canvas(modifier = modifier.size(size)) {
            StreakFlameAgslApi33Bridge.drawFlame(
                scope = this,
                shaderObj = shaderObj,
                brush = shaderBrush,
                timeSec = phaseState?.value ?: 0f,
                tierIndex = tier.tierIndex,
                burst = burst.value,
                isMini = isMini,
            )
        }
        return
    }

    // API 28-32 fallback: multi-layered sculpted Canvas flame
    val outerPath = remember { Path() }
    val corePath = remember { Path() }
    val leftLick = remember { Path() }
    val rightLick = remember { Path() }

    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val phase = phaseState?.value ?: 0f
        val b = burst.value
        val sway1 = if (isLit) sin(phase * 1.4f) else 0f
        val sway2 = if (isLit) sin(phase * 2.8f + 0.9f) else 0f
        val pulse = if (isLit) 0.5f + 0.5f * sin(phase * 2.0f) else 0f

        val activeTip: Color
        val activeMid: Color
        val activeBase: Color
        val activeGlow: Color
        if (tier == StreakFlameTier.PRISM && isLit) {
            val hueT = 0.5f + 0.5f * sin(phase)
            val hueT2 = 0.5f + 0.5f * sin(phase + 2.1f)
            activeTip = Color.White
            activeMid = lerpColor(Color(0xFF38BDF8), Color(0xFFFDE047), hueT)
            activeBase = lerpColor(Color(0xFFEC4899), Color(0xFF8B5CF6), hueT2)
            activeGlow = lerpColor(Color(0xFF22D3EE), Color(0xFFF472B6), hueT)
        } else {
            activeTip = tier.tipColor
            activeMid = tier.midColor
            activeBase = tier.baseColor
            activeGlow = tier.glowColor
        }

        val glowRadius = w * (0.48f + 0.06f * pulse + 0.14f * b)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    activeGlow.copy(alpha = (if (streakDays > 0) 0.44f else 0.12f) + 0.24f * b),
                    activeGlow.copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.50f, h * 0.58f),
                radius = glowRadius,
            ),
            radius = glowRadius,
            center = Offset(w * 0.50f, h * 0.58f),
        )

        if (tier.minDays >= 100 && size > 36.dp) {
            val ringR = w * (0.42f + 0.02f * pulse + 0.04f * b)
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color.Transparent,
                        activeTip.copy(alpha = 0.65f),
                        Color.Transparent,
                        activeMid.copy(alpha = 0.45f),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.50f, h * 0.52f),
                ),
                radius = ringR,
                center = Offset(w * 0.50f, h * 0.52f),
                style = Stroke(width = (w * 0.025f).coerceAtLeast(1.2f)),
            )
        }

        val stretch = 1f + 0.05f * pulse + 0.12f * b
        if (tier.minDays >= 10) {
            leftLick.reset()
            leftLick.moveTo(w * (0.22f - 0.04f * sway2), h * (0.38f - 0.04f * pulse) / stretch)
            leftLick.cubicTo(w * 0.12f, h * 0.54f, w * 0.15f, h * 0.80f, w * 0.37f, h * 0.88f)
            leftLick.cubicTo(w * 0.31f, h * 0.72f, w * 0.29f, h * 0.54f, w * (0.22f - 0.04f * sway2), h * (0.38f - 0.04f * pulse) / stretch)
            leftLick.close()
            drawPath(leftLick, Brush.verticalGradient(listOf(activeTip.copy(alpha = 0.85f), activeMid, activeBase), h * 0.32f, h * 0.90f))

            rightLick.reset()
            rightLick.moveTo(w * (0.79f + 0.04f * sway1), h * (0.36f - 0.04f * sway2) / stretch)
            rightLick.cubicTo(w * 0.89f, h * 0.54f, w * 0.85f, h * 0.80f, w * 0.63f, h * 0.88f)
            rightLick.cubicTo(w * 0.70f, h * 0.72f, w * 0.71f, h * 0.54f, w * (0.79f + 0.04f * sway1), h * (0.36f - 0.04f * sway2) / stretch)
            rightLick.close()
            drawPath(rightLick, Brush.verticalGradient(listOf(activeTip.copy(alpha = 0.85f), activeMid, activeBase), h * 0.32f, h * 0.90f))
        }

        val tipX = w * (0.51f + 0.06f * sway1 + 0.03f * sway2)
        val tipY = (h * (0.10f - 0.03f * pulse - 0.04f * b)).coerceAtLeast(h * 0.04f)
        outerPath.reset()
        outerPath.moveTo(tipX, tipY)
        outerPath.cubicTo(w * (0.67f + 0.04f * sway2), h * 0.30f, w * (0.85f + 0.02f * sway1), h * 0.46f, w * 0.82f, h * 0.68f)
        outerPath.cubicTo(w * 0.80f, h * 0.87f, w * 0.66f, h * 0.94f, w * 0.50f, h * 0.94f)
        outerPath.cubicTo(w * 0.31f, h * 0.94f, w * 0.18f, h * 0.82f, w * 0.19f, h * 0.63f)
        outerPath.cubicTo(w * 0.20f, h * 0.46f, w * (0.31f - 0.04f * sway1), h * 0.37f, w * (0.36f - 0.03f * sway2), h * 0.30f)
        outerPath.cubicTo(w * 0.38f, h * 0.39f, w * 0.42f, h * 0.42f, w * 0.46f, h * 0.34f)
        outerPath.cubicTo(w * (0.49f + 0.03f * sway1), h * 0.26f, w * (0.48f + 0.03f * sway2), h * 0.17f, tipX, tipY)
        outerPath.close()
        drawPath(outerPath, Brush.verticalGradient(listOf(activeTip, activeMid, activeBase), tipY, h * 0.94f))

        val coreTipX = w * (0.51f + 0.03f * sway2)
        val coreTipY = h * (0.42f - 0.03f * pulse - 0.03f * b)
        corePath.reset()
        corePath.moveTo(coreTipX, coreTipY)
        corePath.cubicTo(w * 0.62f, h * 0.52f, w * 0.69f, h * 0.64f, w * 0.66f, h * 0.77f)
        corePath.cubicTo(w * 0.64f, h * 0.86f, w * 0.57f, h * 0.90f, w * 0.50f, h * 0.90f)
        corePath.cubicTo(w * 0.40f, h * 0.90f, w * 0.35f, h * 0.83f, w * 0.36f, h * 0.73f)
        corePath.cubicTo(w * 0.37f, h * 0.61f, w * 0.44f, h * 0.51f, coreTipX, coreTipY)
        corePath.close()
        drawPath(corePath, Brush.verticalGradient(listOf(tier.coreTopColor, tier.coreBottomColor), coreTipY, h * 0.90f))

        if (isLit && tier.sparkCount > 0 && size > 36.dp) {
            val count = tier.sparkCount + if (b > 0.15f) 3 else 0
            for (i in 0 until count) {
                val frac = ((phase * 0.14f) + i * (1f / count)) % 1f
                val spread = sin(i * 2.3f + phase * 1.1f) * (0.22f + 0.10f * frac + 0.10f * b)
                val sx = w * (0.50f + spread)
                val sy = h * (0.52f - frac * (0.48f + 0.12f * b))
                val sr = (w * (0.034f * (1f - frac * 0.65f))).coerceAtLeast(0.9f)
                val alpha = (sin(frac * PI.toFloat()) * (0.85f + 0.15f * b)).coerceIn(0f, 1f)
                drawCircle(
                    color = (if (i % 2 == 0) activeTip else activeMid).copy(alpha = alpha),
                    radius = sr,
                    center = Offset(sx, sy),
                )
            }
        }
    }
}

/**
 * Interactive Liquid Glass streak flame badge used on HomeScreen & YouScreen.
 */
@Composable
fun InteractiveStreakPill(
    streakDays: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    suffix: String = "d",
    extraLabel: String? = null,
) {
    val palette = LocalFerricPalette.current
    val tier = streakTierFor(streakDays)
    var burstCount by remember { mutableIntStateOf(0) }

    Box(
        modifier = modifier
            .ferricPressableScale(0.94f)
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 999.dp,
                accentGlow = tier.glowColor,
                fallbackColor = if (palette.isLight) tier.glowColor.copy(alpha = 0.14f) else Color(0x301A1412),
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(
                        tier.tipColor.copy(alpha = 0.72f),
                        tier.midColor.copy(alpha = 0.34f),
                    ),
                ),
                shape = CircleShape,
            )
            .clickable {
                burstCount++
                onClick()
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnimatedStreakFlame(
                streakDays = streakDays,
                size = 20.dp,
                burstTrigger = burstCount,
            )
            Text(
                text = if (extraLabel != null) "${streakDays}$suffix · $extraLabel" else "${streakDays}$suffix",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
        }
    }
}

/**
 * Interactive Streak Flame card for StatsSheet:
 * - Tap your active earned flame to ignite a live burst & replay your earned celebration.
 * - Future milestones (above max(currentStreak, longestStreak)) stay sealed as Mystery Tiers
 *   with lock icons and no visual spoilers until actually earned by consecutive days of listening.
 */
@Composable
fun StreakFlameShowcaseCard(
    currentStreak: Int,
    longestStreak: Int,
    onCelebrateUnlocked: (Int) -> Unit,
    onLockedMilestoneTap: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFerricPalette.current
    val tier = streakTierFor(currentStreak)
    val tierInk = streakTierInkColor(tier, palette.isLight)
    val maxEarned = maxOf(currentStreak, longestStreak)
    val nextMs = nextStreakMilestone(currentStreak)
    var heroBurst by remember { mutableIntStateOf(0) }
    var lockedNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(lockedNotice) {
        if (lockedNotice != null) {
            delay(3200L)
            lockedNotice = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = palette.cornerRadiusDp,
                accentGlow = tier.glowColor,
                fallbackColor = palette.elevated,
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(
                        tier.tipColor.copy(alpha = 0.45f),
                        tier.baseColor.copy(alpha = 0.22f),
                    ),
                ),
                shape = RoundedCornerShape(palette.cornerRadiusDp),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .ferricPressableScale(0.92f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            heroBurst++
                            if (currentStreak > 0) {
                                onCelebrateUnlocked(currentStreak)
                            } else {
                                lockedNotice = "Play any song for 30s+ to ignite Day 1!"
                                onLockedMilestoneTap(1)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedStreakFlame(
                        streakDays = currentStreak,
                        size = 68.dp,
                        burstTrigger = heroBurst,
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (currentStreak > 0) "$currentStreak-Day Streak" else "Start Your Streak",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "${tier.title} · Best ${longestStreak}d",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = tierInk,
                    )
                    Text(
                        text = if (nextMs != null) {
                            val nextTierNum = streakTierFor(nextMs).tierIndex
                            val rem = (nextMs - currentStreak).coerceAtLeast(1)
                            "$rem day(s) of music to reveal Tier $nextTierNum Mystery Flame (${nextMs}d)"
                        } else {
                            "Peak flame unlocked — Eternal Prism legend!"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }

            if (nextMs != null) {
                val prevFloor = tier.minDays
                val span = (nextMs - prevFloor).coerceAtLeast(1)
                val progress = ((currentStreak - prevFloor).toFloat() / span.toFloat()).coerceIn(0.04f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = tierInk,
                    trackColor = palette.border.copy(alpha = 0.45f),
                )
            }

            Text(
                text = "MILESTONE FLAMES · EARN DAYS TO REVEAL",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = palette.textSecondary,
                letterSpacing = 0.7.sp,
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(STREAK_MILESTONE_DAYS, key = { it }) { msDays ->
                    val unlocked = maxEarned >= msDays
                    val msTier = streakTierFor(msDays)
                    val msInk = streakTierInkColor(msTier, palette.isLight)
                    Box(
                        modifier = Modifier
                            .ferricPressableScale(0.95f)
                            .ferricGlassSurface(
                                palette = palette,
                                cornerRadius = 14.dp,
                                accentGlow = if (unlocked) msTier.glowColor else Color.Unspecified,
                                fallbackColor = if (unlocked) {
                                    msTier.glowColor.copy(alpha = if (palette.isLight) 0.16f else 0.22f)
                                } else {
                                    palette.elevated
                                },
                            )
                            .border(
                                width = 1.dp,
                                color = if (unlocked) msInk.copy(alpha = 0.72f) else palette.border.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(14.dp),
                            )
                            .clickable {
                                if (unlocked) {
                                    lockedNotice = null
                                    onCelebrateUnlocked(msDays)
                                } else {
                                    lockedNotice = "Locked · Listen for $msDays consecutive days to reveal this mystery flame!"
                                    onLockedMilestoneTap(msDays)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (unlocked) {
                                AnimatedStreakFlame(
                                    streakDays = msDays,
                                    size = 20.dp,
                                    animated = true,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "Locked tier",
                                    tint = palette.textSecondary.copy(alpha = 0.65f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Column {
                                Text(
                                    text = "${msDays}d",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (unlocked) palette.textPrimary else palette.textSecondary.copy(alpha = 0.72f),
                                )
                                Text(
                                    text = if (unlocked) msTier.title.substringBefore(" ") else "Mystery",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (unlocked) msInk else palette.textSecondary.copy(alpha = 0.55f),
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = lockedNotice != null,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(220)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .ferricGlassSurface(
                            palette = palette,
                            cornerRadius = 12.dp,
                            accentGlow = tier.glowColor,
                            fallbackColor = palette.elevated,
                        )
                        .border(1.dp, tierInk.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = tierInk,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = lockedNotice.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textPrimary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * TikTok-style full-screen streak ignition popup overlay with radial shockwave, ember burst,
 * spring-overshoot volumetric GPU flame reveal, and rolling day counter.
 */
@Composable
fun StreakCelebrationOverlay(
    visible: Boolean,
    streakDays: Int,
    previousStreak: Int,
    isPreview: Boolean = false,
    onDismiss: () -> Unit,
) {
    val tier = streakTierFor(streakDays)
    val isMilestone = isMajorStreakMilestone(streakDays)
    val nextMs = nextStreakMilestone(streakDays)

    val flameScale = remember { Animatable(0.22f) }
    val shockwave = remember { Animatable(0f) }
    val contentReveal = remember { Animatable(0f) }
    val counterPunch = remember { Animatable(1f) }
    var shownCount by remember { mutableIntStateOf(previousStreak.coerceAtLeast(0)) }
    var flameBurst by remember { mutableIntStateOf(0) }

    LaunchedEffect(visible, streakDays) {
        if (!visible || streakDays <= 0) return@LaunchedEffect
        val startCount = if (previousStreak in 0 until streakDays && streakDays - previousStreak <= 5) {
            previousStreak
        } else {
            (streakDays - 1).coerceAtLeast(0)
        }
        shownCount = startCount
        flameScale.snapTo(0.20f)
        shockwave.snapTo(0f)
        contentReveal.snapTo(0f)
        counterPunch.snapTo(1f)
        flameBurst++

        launch {
            flameScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow,
                ),
            )
        }
        launch {
            shockwave.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 860, easing = FerricPageEasing),
            )
        }
        launch {
            delay(140L)
            contentReveal.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 440, easing = FerricPageEasing),
            )
        }
        delay(260L)
        shownCount = streakDays
        flameBurst++
        counterPunch.snapTo(1.24f)
        counterPunch.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }

    AnimatedVisibility(
        visible = visible && streakDays > 0,
        enter = fadeIn(tween(260, easing = FerricPageEasing)),
        exit = fadeOut(tween(220, easing = FerricPageEasing)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            tier.baseColor.copy(alpha = 0.30f),
                            Color(0xDE05070E),
                        ),
                    ),
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            // Dual radial shockwave ring + erupting ember starburst
            Canvas(modifier = Modifier.size(320.dp)) {
                val p = shockwave.value
                if (p in 0.01f..0.99f) {
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.42f
                    val ringR = size.minDimension * (0.14f + 0.42f * p)
                    val ringAlpha = ((1f - p) * (if (isMilestone) 0.92f else 0.70f)).coerceIn(0f, 1f)
                    drawCircle(
                        color = tier.tipColor.copy(alpha = ringAlpha),
                        radius = ringR,
                        center = Offset(cx, cy),
                        style = Stroke(width = (5.5f * (1f - p) + 1.5f)),
                    )
                    val ring2R = size.minDimension * (0.08f + 0.50f * p)
                    drawCircle(
                        color = tier.midColor.copy(alpha = ringAlpha * 0.58f),
                        radius = ring2R,
                        center = Offset(cx, cy),
                        style = Stroke(width = (3.0f * (1f - p) + 1f)),
                    )
                    val sparkTotal = if (isMilestone) 24 else 16
                    for (i in 0 until sparkTotal) {
                        val ang = (i.toFloat() / sparkTotal) * (2.0 * PI).toFloat() + p * 0.42f
                        val dist = size.minDimension * (0.10f + (0.35f + (i % 3) * 0.08f) * p)
                        val sx = cx + cos(ang) * dist
                        val sy = cy + sin(ang) * dist - p * 36f
                        val rad = ((if (i % 3 == 0) 5.2f else 3.2f) * (1f - p * 0.72f)).coerceAtLeast(1f)
                        val col = when (i % 3) {
                            0 -> tier.tipColor
                            1 -> tier.midColor
                            else -> tier.glowColor
                        }
                        drawCircle(
                            color = col.copy(alpha = ((1f - p) * 0.95f).coerceIn(0f, 1f)),
                            radius = rad,
                            center = Offset(sx, sy),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .widthIn(max = 336.dp)
                    .padding(horizontal = 24.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(182.dp)
                        .graphicsLayer {
                            scaleX = flameScale.value
                            scaleY = flameScale.value
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { flameBurst++ },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedStreakFlame(
                        streakDays = streakDays,
                        size = 176.dp,
                        burstTrigger = flameBurst,
                    )
                }

                Column(
                    modifier = Modifier.graphicsLayer {
                        alpha = contentReveal.value
                        translationY = (1f - contentReveal.value) * 28f
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(tier.glowColor.copy(alpha = 0.24f))
                            .border(1.dp, tier.tipColor.copy(alpha = 0.72f), CircleShape)
                            .padding(horizontal = 14.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = when {
                                isPreview -> "UNLOCKED FLAME · ${tier.title.uppercase()}"
                                streakDays == 1 -> "FIRST SPARK LIT!"
                                isMilestone -> "NEW FLAME UNLOCKED · ${tier.title.uppercase()}"
                                else -> "STREAK IGNITED · ${tier.title.uppercase()}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Black,
                            color = tier.tipColor,
                            letterSpacing = 0.9.sp,
                        )
                    }

                    Text(
                        text = "$shownCount",
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 64.sp,
                            fontWeight = FontWeight.Black,
                        ),
                        color = Color.White,
                        modifier = Modifier.graphicsLayer {
                            scaleX = counterPunch.value
                            scaleY = counterPunch.value
                        },
                    )
                    Text(
                        text = if (shownCount == 1) "DAY LISTENING STREAK" else "DAYS LISTENING STREAK",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tier.midColor,
                        letterSpacing = 1.4.sp,
                    )
                    Text(
                        text = if (nextMs != null) {
                            val nextTierNum = streakTierFor(nextMs).tierIndex
                            "Synced across phone & laptop · ${nextMs - streakDays}d to reveal Tier $nextTierNum Mystery Flame (${nextMs}d)"
                        } else {
                            "Eternal Prism unlocked — synced across all your devices!"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.80f),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    val btnInk = if (tier.midColor.luminance() > 0.55f) Color.Black else Color.White
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tier.midColor,
                            contentColor = btnInk,
                        ),
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth(0.76f),
                    ) {
                        Text(
                            text = "Keep Vibing",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}
