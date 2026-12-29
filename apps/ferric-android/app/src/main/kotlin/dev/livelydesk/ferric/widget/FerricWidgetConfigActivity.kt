package dev.livelydesk.ferric.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.livelydesk.ferric.FerricApp
import dev.livelydesk.ferric.core.PlaybackProgress
import dev.livelydesk.ferric.formatDurationMs
import dev.livelydesk.ferric.ui.components.AuroraBackdrop
import dev.livelydesk.ferric.ui.components.FerricCustomPhotoBackdrop
import dev.livelydesk.ferric.ui.theme.FerricSlimSlider
import dev.livelydesk.ferric.ui.theme.FerricTheme
import dev.livelydesk.ferric.ui.theme.LegacyStaticBackdropBlurEffect
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.ferricBackdropSource
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.ui.theme.rememberFerricBackdropState
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private enum class WidgetVariant { LIQUID_GLASS, COMPACT_STRIP, SQUARE_COVER }

private val FerricWidgetConfigSaver = listSaver<FerricWidgetConfig, Any>(
    save = { cfg ->
        listOf(
            cfg.style.id,
            cfg.accentSwatchIndex,
            cfg.glassShine,
            cfg.glassThickness,
            cfg.cornerRoundness,
            cfg.frost,
            cfg.coverShape.id,
            cfg.textSize.id,
            cfg.playButtonStyle.id,
            cfg.showCover,
            cfg.showProgressBar,
            cfg.showTime,
            cfg.showLikeButton,
            cfg.showPrevNext,
            cfg.showStreak,
        )
    },
    restore = { list ->
        FerricWidgetConfig(
            style = FerricWidgetStyle.fromId(list[0] as String),
            accentSwatchIndex = (list[1] as Int).coerceIn(-1, FerricWidgetConfig.ACCENT_SWATCHES.lastIndex),
            glassShine = (list[2] as Float).coerceIn(0f, 1f),
            glassThickness = (list[3] as Float).coerceIn(0f, 1f),
            cornerRoundness = (list[4] as Float).coerceIn(0f, 1f),
            frost = (list[5] as Float).coerceIn(0f, 1f),
            coverShape = WidgetCoverShape.fromId(list[6] as String),
            textSize = WidgetTextSize.fromId(list[7] as String),
            playButtonStyle = WidgetPlayButtonStyle.fromId(list[8] as String),
            showCover = list[9] as Boolean,
            showProgressBar = list[10] as Boolean,
            showTime = list[11] as Boolean,
            showLikeButton = list[12] as Boolean,
            showPrevNext = list[13] as Boolean,
            showStreak = list[14] as Boolean,
        )
    },
)

/**
 * Reconfigurable Home-Screen Widget settings for optical Liquid Glass customization:
 * supports Glass, Clear glass (pure wallpaper-through glass without cover background), Dark, Light,
 * Cover colour, accent swatches, shine/thickness/roundness/frost sliders, and visibility toggles.
 */
class FerricWidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        setResult(RESULT_CANCELED)

        val appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        val widgetInfo = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)
        } else {
            null
        }
        val providerClassName = widgetInfo?.provider?.className.orEmpty()
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID ||
            widgetInfo == null ||
            widgetInfo.provider.packageName != packageName
        ) {
            finish()
            return
        }
        val widgetVariant = when {
            providerClassName.endsWith("CompactStripWidgetProvider") -> WidgetVariant.COMPACT_STRIP
            providerClassName.endsWith("SquareCoverWidgetProvider") -> WidgetVariant.SQUARE_COVER
            else -> WidgetVariant.LIQUID_GLASS
        }

        val app = application as FerricApp
        val store = app.store
        store.bootstrapLibrary()

        setContent {
            val state by store.uiState.collectAsStateWithLifecycle()
            val backdropState = rememberFerricBackdropState()
            FerricTheme(
                themeConfig = state.themeConfig,
                coverShade = state.coverShade,
                backdropState = backdropState,
            ) {
                val palette = LocalFerricPalette.current
                LaunchedEffect(palette.isLight) {
                    enableEdgeToEdge(
                        statusBarStyle = if (palette.isLight) {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        },
                        navigationBarStyle = if (palette.isLight) {
                            SystemBarStyle.light(
                                AndroidColor.TRANSPARENT,
                                AndroidColor.argb(0x80, 0x1B, 0x1B, 0x1B),
                            )
                        } else {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        },
                    )
                }

                var config by rememberSaveable(appWidgetId, stateSaver = FerricWidgetConfigSaver) {
                    mutableStateOf(FerricWidgetPrefs.load(this, appWidgetId))
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.canvas),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .ferricBackdropSource(
                                backdrop = backdropState,
                                enabled = palette.isLiquidGlass,
                            ),
                    ) {
                        val customBgPath = state.customBgImagePath
                        if (!customBgPath.isNullOrBlank()) {
                            FerricCustomPhotoBackdrop(
                                imagePath = customBgPath,
                                dim = state.customBgDim,
                                blur = state.customBgBlur,
                                scale = state.customBgScale,
                                offsetX = state.customBgOffsetX,
                                offsetY = state.customBgOffsetY,
                                isLight = palette.isLight,
                                onLoaded = { backdropState.requestRefresh() },
                            )
                        } else if (palette.isLiquidGlass) {
                            AuroraBackdrop(
                                colors = state.coverShade,
                                baseCanvas = palette.canvas,
                                isPlaying = false,
                                intensity = 0.86f,
                            )
                        }
                    }

                    LegacyStaticBackdropBlurEffect(
                        backdrop = backdropState,
                        enabled = palette.isLiquidGlass,
                    )

                    WidgetSettingsScreen(
                        config = config,
                        variant = widgetVariant,
                        state = state,
                        onConfigChange = { config = it },
                        onReset = { config = FerricWidgetConfig() },
                        onCancel = { finish() },
                        onDone = {
                            FerricWidgetPrefs.save(this@FerricWidgetConfigActivity, appWidgetId, config)
                            FerricWidgetUpdater.updateAll(applicationContext, state)
                            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                                setResult(
                                    RESULT_OK,
                                    Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
                                )
                            } else {
                                setResult(RESULT_OK)
                            }
                            finish()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WidgetSettingsScreen(
    config: FerricWidgetConfig,
    variant: WidgetVariant,
    state: dev.livelydesk.ferric.core.PlaybackUiState,
    onConfigChange: (FerricWidgetConfig) -> Unit,
    onReset: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalFerricPalette.current
    var coverBmp by remember { mutableStateOf<Bitmap?>(null) }
    val snap = remember(state) {
        val progress = (context.applicationContext as? dev.livelydesk.ferric.FerricApp)
            ?.store
            ?.playbackProgress
            ?.value
            ?: PlaybackProgress()
        FerricWidgetUpdater.resolveDisplaySnapshot(
            context,
            state,
            progress,
            persistToPrefs = false,
        )
    }
    val artUrl = snap.thumbnailUrl

    LaunchedEffect(artUrl) {
        val diskBmp = FerricWidgetPrefs.loadLastCoverBitmap(context, artUrl)
        if (diskBmp != null) {
            coverBmp = diskBmp
        }
        if (artUrl.isNullOrBlank()) {
            if (diskBmp == null) coverBmp = null
            return@LaunchedEffect
        }
        val fetched = dev.livelydesk.ferric.core.runCatchingCancelSafe {
            val loader = SingletonImageLoader.get(context.applicationContext)
            val req = ImageRequest.Builder(context.applicationContext)
                .data(artUrl)
                .size(256, 256)
                .allowHardware(false)
                .build()
            (loader.execute(req) as? SuccessResult)?.image?.toBitmap()
        }.getOrNull()
        if (fetched != null) {
            coverBmp = fetched
            FerricWidgetPrefs.saveLastCoverBitmap(context, artUrl, fetched)
        } else if (diskBmp == null) {
            coverBmp = null
        }
    }

    val doneInk = if (palette.accent.luminance() > 0.55f) Color(0xFF101116) else Color.White
    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 0.dp,
                        fallbackColor = palette.canvas.copy(alpha = 0.94f),
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, palette.border),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.textPrimary),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Button(
                    onClick = onDone,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = doneInk,
                    ),
                    modifier = Modifier
                        .weight(1.4f)
                        .height(50.dp),
                ) {
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Widget settings",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                )
                TextButton(onClick = onReset) {
                    Text(
                        text = "Reset",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.textSecondary,
                    )
                }
            }

            // Live preview frame simulating home wallpaper behind Clear glass / Glass
            val cachedStreak = remember { FerricWidgetPrefs.loadLastKnownStreak(context) }
            val resolvedStreak = (state.listeningStats?.currentStreakDays?.toInt() ?: 0).let {
                if (it > 0) it else if (cachedStreak > 0) cachedStreak else 1
            }
            LiveWidgetPreviewBox(
                config = config,
                title = snap.title,
                artist = snap.artist,
                durationMs = snap.durationMs.takeIf { it > 0L } ?: 238_000L,
                isPlaying = snap.isPlaying,
                liked = snap.liked,
                streakDays = resolvedStreak,
                artBitmap = coverBmp,
                cachedAccentArgb = snap.cachedAccentArgb,
                coverShade = state.coverShade,
            )

            Text(
                text = "The size comes from the widget you picked in the widget list (4x2, 4x1, or 2x2). Long-press the widget on your home screen anytime to resize or reopen Widget settings.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )

            Text("Style", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FerricWidgetStyle.entries.forEach { st ->
                    ConfigPill(
                        label = st.label,
                        selected = config.style == st,
                        onClick = { onConfigChange(config.copy(style = st)) },
                    )
                }
            }

            Text("Accent colour", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                ConfigPill(
                    label = "From the cover",
                    selected = config.accentSwatchIndex == -1,
                    onClick = { onConfigChange(config.copy(accentSwatchIndex = -1)) },
                )
                FerricWidgetConfig.ACCENT_SWATCHES.forEachIndexed { idx, argb ->
                    val selected = config.accentSwatchIndex == idx
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .then(
                                if (selected) {
                                    Modifier.border(2.5.dp, palette.textPrimary, CircleShape)
                                } else {
                                    Modifier
                                },
                            )
                            .clickable { onConfigChange(config.copy(accentSwatchIndex = idx)) },
                    )
                }
            }

            SliderSettingRow(
                label = "Glass shine: ${(config.glassShine * 100).roundToInt()}%",
                value = config.glassShine,
                onValueChange = { onConfigChange(config.copy(glassShine = it)) },
            )
            SliderSettingRow(
                label = "Glass thickness (lens + rim): ${(config.glassThickness * 100).roundToInt()}%",
                value = config.glassThickness,
                onValueChange = { onConfigChange(config.copy(glassThickness = it)) },
            )
            SliderSettingRow(
                label = "Corner roundness: ${(config.cornerRoundness * 100).roundToInt()}%",
                value = config.cornerRoundness,
                onValueChange = { onConfigChange(config.copy(cornerRoundness = it)) },
            )
            SliderSettingRow(
                label = "Frost (cover blur): ${(config.frost * 100).roundToInt()}%",
                value = config.frost,
                onValueChange = { onConfigChange(config.copy(frost = it)) },
            )

            Text("Cover shape", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WidgetCoverShape.entries.forEach { shape ->
                    ConfigPill(
                        label = shape.label,
                        selected = config.coverShape == shape,
                        onClick = { onConfigChange(config.copy(coverShape = shape)) },
                    )
                }
            }

            Text("Size (text & controls)", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WidgetTextSize.entries.forEach { sz ->
                    ConfigPill(
                        label = sz.label,
                        selected = config.textSize == sz,
                        onClick = { onConfigChange(config.copy(textSize = sz)) },
                    )
                }
            }

            Text("Play button", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WidgetPlayButtonStyle.entries.forEach { pb ->
                    ConfigPill(
                        label = pb.label,
                        selected = config.playButtonStyle == pb,
                        onClick = { onConfigChange(config.copy(playButtonStyle = pb)) },
                    )
                }
            }

            ToggleRow("Show cover", config.showCover) {
                onConfigChange(config.copy(showCover = it))
            }
            if (variant == WidgetVariant.LIQUID_GLASS) {
                ToggleRow("Show progress bar", config.showProgressBar) {
                    onConfigChange(config.copy(showProgressBar = it))
                }
                ToggleRow("Show time", config.showTime) {
                    onConfigChange(config.copy(showTime = it))
                }
            }
            if (variant != WidgetVariant.COMPACT_STRIP) {
                ToggleRow("Show like button", config.showLikeButton) {
                    onConfigChange(config.copy(showLikeButton = it))
                }
            }
            ToggleRow(
                label = if (variant == WidgetVariant.SQUARE_COVER) "Show next button" else "Show previous and next",
                checked = config.showPrevNext,
            ) {
                onConfigChange(config.copy(showPrevNext = it))
            }
            if (variant == WidgetVariant.LIQUID_GLASS) {
                ToggleRow("Show streak", config.showStreak) {
                    onConfigChange(config.copy(showStreak = it))
                }
            }
        }
    }
}

@Composable
private fun LiveWidgetPreviewBox(
    config: FerricWidgetConfig,
    title: String,
    artist: String,
    durationMs: Long,
    isPlaying: Boolean,
    liked: Boolean,
    streakDays: Int,
    artBitmap: Bitmap?,
    cachedAccentArgb: Int?,
    coverShade: dev.livelydesk.ferric.ui.theme.CoverShadeColors,
) {
    val context = LocalContext.current
    val wpTint = remember { FerricWidgetRenderer.sampleWallpaperTint(context) }
    val renderMutex = remember { Mutex() }
    var bgBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(
        config.style,
        config.accentSwatchIndex,
        config.glassShine,
        config.glassThickness,
        config.cornerRoundness,
        config.frost,
        artBitmap,
        coverShade,
        wpTint,
    ) {
        delay(42L)
        val effectCtx = currentCoroutineContext()
        val rendered = renderMutex.withLock {
            withContext(Dispatchers.Default) {
                FerricWidgetRenderer.renderGlassBackgroundBitmap(
                    widthPx = 528,
                    heightPx = 256,
                    config = config,
                    artBitmap = artBitmap,
                    coverShade = coverShade,
                    pxPerDp = 1.6f,
                    wallpaperTintArgb = wpTint,
                    isCancelled = { !effectCtx.isActive },
                )
            }
        }
        if (effectCtx.isActive) {
            bgBitmap = rendered
        }
    }
    val isLight = config.style == FerricWidgetStyle.LIGHT
    val accentColor = remember(config.accentSwatchIndex, coverShade, artBitmap, cachedAccentArgb, isLight) {
        Color(
            FerricWidgetRenderer.resolveAccentArgb(
                config,
                coverShade,
                artBitmap = artBitmap,
                cachedAccentArgb = cachedAccentArgb,
                isLight = isLight,
            ),
        )
    }
    val shapedCover = remember(artBitmap, config.coverShape, config.showCover, accentColor, isLight) {
        if (config.showCover && artBitmap != null) {
            FerricWidgetRenderer.shapeCoverBitmap(artBitmap, config.coverShape)
        } else if (config.showCover) {
            FerricWidgetRenderer.renderFerricFallbackCover(context, config.coverShape, accentColor.toArgb(), isLight)
        } else {
            null
        }
    }
    val fgPrimary = if (isLight) Color(0xFF14161C) else Color.White
    val fgSecondary = if (isLight) Color(0xCC242832) else Color(0xD8FFFFFF)
    val playKind = if (isPlaying) "pause" else "play"
    val playIconBmp = remember(playKind, config.playButtonStyle, accentColor, isLight) {
        val fill = if (config.playButtonStyle == WidgetPlayButtonStyle.ROUND) {
            AndroidColor.rgb(
                (accentColor.red * 255).roundToInt(),
                (accentColor.green * 255).roundToInt(),
                (accentColor.blue * 255).roundToInt(),
            )
        } else {
            null
        }
        val fg = if (fill != null) {
            if (isLight) AndroidColor.WHITE else AndroidColor.rgb(16, 18, 24)
        } else {
            if (isLight) AndroidColor.rgb(20, 22, 28) else AndroidColor.WHITE
        }
        FerricWidgetRenderer.renderTransportIcon(playKind, fg, fill)
    }

    val palette = LocalFerricPalette.current
    // Simulated rich wallpaper with luminous orbs & architectural lines so Liquid Glass refraction
    // and Clear glass translucency stay unmistakably visible during live slider tuning
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .border(1.dp, palette.border.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        Color(0xFF1A2838),
                        Color(0xFF3E4E5E),
                        Color(0xFF8C7046),
                    ),
                ),
            ),
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x99F5C26B), Color.Transparent),
                    center = Offset(w * 0.18f, h * 0.22f),
                    radius = w * 0.42f,
                ),
                radius = w * 0.42f,
                center = Offset(w * 0.18f, h * 0.22f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x8838BDF8), Color.Transparent),
                    center = Offset(w * 0.84f, h * 0.78f),
                    radius = w * 0.44f,
                ),
                radius = w * 0.44f,
                center = Offset(w * 0.84f, h * 0.78f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x66EC4899), Color.Transparent),
                    center = Offset(w * 0.55f, h * 0.15f),
                    radius = w * 0.30f,
                ),
                radius = w * 0.30f,
                center = Offset(w * 0.55f, h * 0.15f),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
                .height(198.dp),
        ) {
            bgBitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (config.showCover && shapedCover != null) {
                        Image(
                            bitmap = shapedCover.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.size(config.textSize.coverDp.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = title,
                            fontSize = config.textSize.titleSp.sp,
                            fontWeight = FontWeight.Bold,
                            color = fgPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = artist,
                            fontSize = config.textSize.artistSp.sp,
                            color = fgSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (config.showStreak && streakDays > 0) {
                        val streakBmp = remember(streakDays, isLight) {
                            FerricWidgetRenderer.renderStreakBadgeBitmap(streakDays, isLight)
                        }
                        Spacer(Modifier.width(8.dp))
                        Image(
                            bitmap = streakBmp.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .height(26.dp)
                                .align(Alignment.Top),
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val useSideSpacers = !(config.showLikeButton && config.showPrevNext)
                    if (useSideSpacers) {
                        Spacer(Modifier.weight(0.4f))
                    }
                    if (config.showPrevNext) {
                        val prevBmp = remember(isLight) {
                            FerricWidgetRenderer.renderTransportIcon(
                                "prev",
                                if (isLight) AndroidColor.rgb(20, 22, 28) else AndroidColor.WHITE,
                            )
                        }
                        Image(
                            bitmap = prevBmp.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .size(config.textSize.prevNextDp.dp)
                                .padding(4.dp),
                        )
                        Spacer(Modifier.weight(1f))
                    }
                    Image(
                        bitmap = playIconBmp.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .size(config.textSize.playDp.dp)
                            .padding(2.dp),
                    )
                    if (config.showPrevNext) {
                        Spacer(Modifier.weight(1f))
                        val nextBmp = remember(isLight) {
                            FerricWidgetRenderer.renderTransportIcon(
                                "next",
                                if (isLight) AndroidColor.rgb(20, 22, 28) else AndroidColor.WHITE,
                            )
                        }
                        Image(
                            bitmap = nextBmp.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .size(config.textSize.prevNextDp.dp)
                                .padding(4.dp),
                        )
                    }
                    if (config.showLikeButton) {
                        Spacer(Modifier.weight(1f))
                        val likeIcon = remember(liked, accentColor, isLight) {
                            val col = if (liked) {
                                AndroidColor.rgb(
                                    (accentColor.red * 255).roundToInt(),
                                    (accentColor.green * 255).roundToInt(),
                                    (accentColor.blue * 255).roundToInt(),
                                )
                            } else if (isLight) {
                                AndroidColor.rgb(20, 22, 28)
                            } else {
                                AndroidColor.WHITE
                            }
                            FerricWidgetRenderer.renderTransportIcon(if (liked) "heart_on" else "heart_off", col)
                        }
                        Image(
                            bitmap = likeIcon.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .size(config.textSize.likeDp.dp)
                                .padding(4.dp),
                        )
                    }
                    if (useSideSpacers) {
                        Spacer(Modifier.weight(0.4f))
                    }
                }

                if (config.showProgressBar || config.showTime) {
                    val elapsedPreviewMs = (durationMs * 0.65).roundToInt().toLong().coerceAtLeast(1_000L)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (config.showTime) {
                            Text(
                                text = formatDurationMs(elapsedPreviewMs),
                                fontSize = config.textSize.timeSp.sp,
                                color = fgSecondary,
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        if (config.showProgressBar) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (isLight) Color.Black.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.30f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.65f)
                                        .height(7.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(accentColor),
                                )
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (config.showTime) {
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = formatDurationMs(durationMs),
                                fontSize = config.textSize.timeSp.sp,
                                color = fgSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    Box(
        modifier = Modifier
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 12.dp,
                accentGlow = if (selected) palette.accent else Color.Unspecified,
                fallbackColor = if (selected) palette.accent.copy(alpha = 0.22f) else palette.elevated,
            )
            .border(
                width = if (selected) 1.25.dp else 1.dp,
                color = if (selected) palette.accent.copy(alpha = 0.82f) else palette.border.copy(alpha = 0.45f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) palette.textPrimary else palette.textSecondary,
        )
    }
}

@Composable
private fun SliderSettingRow(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
) {
    val palette = LocalFerricPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(4.dp))
        FerricSlimSlider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1f,
        )
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val thumbInk = if (palette.accent.luminance() > 0.55f) Color(0xFF101116) else Color.White
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary,
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = thumbInk,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.elevated,
                uncheckedBorderColor = palette.border,
            ),
        )
    }
}
