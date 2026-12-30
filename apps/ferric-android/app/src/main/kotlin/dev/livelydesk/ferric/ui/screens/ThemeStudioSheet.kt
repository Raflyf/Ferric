package dev.livelydesk.ferric.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Upload
import dev.livelydesk.ferric.ui.components.FerricCustomPhotoBackdrop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import dev.livelydesk.ferric.BuildConfig
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import dev.livelydesk.ferric.ui.components.LocalSeasonalLedges
import dev.livelydesk.ferric.ui.components.SeasonalAmbientOverlay
import dev.livelydesk.ferric.ui.components.SeasonalLedgeRegistry
import dev.livelydesk.ferric.ui.components.ambientEffectLabel
import dev.livelydesk.ferric.ui.components.currentCalendarMonth1To12
import dev.livelydesk.ferric.ui.components.formatSeasonalPreviewSubtitle
import dev.livelydesk.ferric.ui.components.reportSeasonalLedge
import dev.livelydesk.ferric.ui.components.resolveSeasonalAmbientEffect
import java.util.Locale
import dev.livelydesk.ferric.ui.theme.FerricChoicePill
import dev.livelydesk.ferric.ui.theme.FerricModalBottomSheet
import dev.livelydesk.ferric.ui.theme.FerricSlimSlider
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.ui.theme.ferricPressableScale
import uniffi.ferric_mobile_ffi.FfiThemeConfig

private data class ThemePresetCardSpec(
    val name: String,
    val tagline: String,
    val swatchBg: Color,
    val swatchAccent: Color,
)

private val THEME_PRESETS = listOf(
    ThemePresetCardSpec("Liquid Glass", "AGSL Lens + Aurora", Color(0xFF141826), Color(0xFF8AB4F8)),
    ThemePresetCardSpec("AMOLED Black", "Pure #000 OLED", Color(0xFF000000), Color(0xFFE86A2C)),
    ThemePresetCardSpec("Obsidian Studio", "Studio dark slate", Color(0xFF0D0E12), Color(0xFFE86A2C)),
    ThemePresetCardSpec("Warm Cream Light", "High-contrast paper", Color(0xFFF3EEE3), Color(0xFFD9541E)),
)

private val UI_FONTS = listOf(
    "DM Sans",
    "Figtree",
    "Space Grotesk",
    "JetBrains Mono",
)

private val PLAYER_LAYOUTS = listOf(
    "full_bleed" to "Full-Bleed",
    "liquid_glass" to "Liquid Glass",
    "standard" to "Standard",
)

private val AMBIENT_EFFECTS = listOf(
    "auto" to "Auto",
    "off" to "Off",
    "snow" to "Snow",
    "sakura" to "Sakura",
    "autumn_maple" to "Maple",
    "shooting_stars" to "Stars",
    "fireflies" to "Fireflies",
    "rain" to "Rain",
    "bokeh" to "Bokeh",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeStudioSheet(
    themeConfig: FfiThemeConfig?,
    customBgImagePath: String? = null,
    customBgDim: Float = 0.42f,
    customBgBlur: Float = 0.0f,
    customBgScale: Float = 1.0f,
    customBgOffsetX: Float = 0.0f,
    customBgOffsetY: Float = 0.0f,
    onPickCustomBgPhoto: (Uri) -> Unit = {},
    onClearCustomBgPhoto: () -> Unit = {},
    onOpenCustomBgFraming: () -> Unit = {},
    onPreviewCustomBgStyle: (Float, Float, Float, Float, Float) -> Unit = { _, _, _, _, _ -> },
    onUpdateCustomBgStyle: (Float, Float, Float, Float, Float) -> Unit = { _, _, _, _, _ -> },
    onDismiss: () -> Unit,
    onApplyPreset: (String) -> Unit,
    onUpdateTheme: (FfiThemeConfig) -> Unit,
    onPreviewTheme: (FfiThemeConfig) -> Unit = onUpdateTheme,
    onImportThemeJson: () -> Unit,
    onExportThemeJson: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val bgPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) onPickCustomBgPhoto(uri)
    }
    var draftBgDim by remember(customBgImagePath) { mutableFloatStateOf(customBgDim.coerceIn(0f, 0.85f)) }
    var draftBgBlur by remember(customBgImagePath) { mutableFloatStateOf(customBgBlur.coerceIn(0f, 1.0f)) }
    var draftBgScale by remember(customBgImagePath) { mutableFloatStateOf(customBgScale.coerceIn(0.5f, 3.0f)) }
    var draftBgOffsetX by remember(customBgImagePath) { mutableFloatStateOf(customBgOffsetX.coerceIn(-1.0f, 1.0f)) }
    var draftBgOffsetY by remember(customBgImagePath) { mutableFloatStateOf(customBgOffsetY.coerceIn(-1.0f, 1.0f)) }
    var draggingBgStyle by remember { mutableStateOf(false) }
    LaunchedEffect(customBgDim, customBgBlur, customBgScale, customBgOffsetX, customBgOffsetY) {
        if (!draggingBgStyle) {
            draftBgDim = customBgDim.coerceIn(0f, 0.85f)
            draftBgBlur = customBgBlur.coerceIn(0f, 1.0f)
            draftBgScale = customBgScale.coerceIn(0.5f, 3.0f)
            draftBgOffsetX = customBgOffsetX.coerceIn(-1.0f, 1.0f)
            draftBgOffsetY = customBgOffsetY.coerceIn(-1.0f, 1.0f)
        }
    }
    var draftOpacity by remember(themeConfig?.name) {
        mutableFloatStateOf((themeConfig?.acrylicOpacity ?: 0.62f).coerceIn(0.15f, 0.95f))
    }
    var draftRadius by remember(themeConfig?.name) {
        mutableFloatStateOf((themeConfig?.cornerRadiusPx ?: 20f).coerceIn(0f, 28f))
    }
    var draftAmbIntensity by remember(themeConfig?.name) {
        mutableFloatStateOf((themeConfig?.ambientIntensity ?: 0.65f).coerceIn(0.15f, 1.0f))
    }
    var draftAmbSpeed by remember(themeConfig?.name) {
        mutableFloatStateOf((themeConfig?.ambientSpeed ?: 1.0f).coerceIn(0.4f, 1.8f))
    }
    var draggingOpacity by remember { mutableStateOf(false) }
    var draggingRadius by remember { mutableStateOf(false) }
    var draggingAmbInt by remember { mutableStateOf(false) }
    var draggingAmbSpd by remember { mutableStateOf(false) }
    var lastBgPreviewMs by remember { mutableLongStateOf(0L) }
    var lastThemePreviewMs by remember { mutableLongStateOf(0L) }
    fun dispatchLiveBgPreview(dim: Float, blur: Float, scale: Float, ox: Float, oy: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastBgPreviewMs >= 16L) {
            lastBgPreviewMs = now
            onPreviewCustomBgStyle(dim, blur, scale, ox, oy)
        }
    }
    fun dispatchLiveThemePreview(nextTheme: FfiThemeConfig) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastThemePreviewMs >= 16L) {
            lastThemePreviewMs = now
            onPreviewTheme(nextTheme)
        }
    }
    LaunchedEffect(themeConfig?.acrylicOpacity) {
        if (themeConfig != null && !draggingOpacity) {
            draftOpacity = themeConfig.acrylicOpacity.coerceIn(0.15f, 0.95f)
        }
    }
    LaunchedEffect(themeConfig?.cornerRadiusPx) {
        if (themeConfig != null && !draggingRadius) {
            draftRadius = themeConfig.cornerRadiusPx.coerceIn(0f, 28f)
        }
    }
    LaunchedEffect(themeConfig?.ambientIntensity) {
        if (themeConfig != null && !draggingAmbInt) {
            draftAmbIntensity = themeConfig.ambientIntensity.coerceIn(0.15f, 1.0f)
        }
    }
    LaunchedEffect(themeConfig?.ambientSpeed) {
        if (themeConfig != null && !draggingAmbSpd) {
            draftAmbSpeed = themeConfig.ambientSpeed.coerceIn(0.4f, 1.8f)
        }
    }
    val latestThemeConfig by rememberUpdatedState(themeConfig)
    val latestOnUpdateBgStyle by rememberUpdatedState(onUpdateCustomBgStyle)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            if (draggingBgStyle) {
                latestOnUpdateBgStyle(draftBgDim, draftBgBlur, draftBgScale, draftBgOffsetX, draftBgOffsetY)
            }
            val base = latestThemeConfig
            if (base != null && (draggingOpacity || draggingRadius || draggingAmbInt || draggingAmbSpd)) {
                onUpdateTheme(
                    base.copy(
                        acrylicOpacity = draftOpacity.coerceIn(0.15f, 0.95f),
                        cornerRadiusPx = draftRadius.coerceIn(0f, 28f),
                        ambientIntensity = draftAmbIntensity.coerceIn(0.15f, 1.0f),
                        ambientSpeed = draftAmbSpeed.coerceIn(0.4f, 1.8f),
                    ),
                )
            }
        }
    }

    FerricModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "ts_header") {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Theme & Visual Studio", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                    Text(
                        "100% compatible with Ferric Desktop v${BuildConfig.VERSION_NAME} .ferric-theme.json files.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                }
            }

            item(key = "ts_presets") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(THEME_PRESETS, key = { it.name }) { preset ->
                    val selected = themeConfig?.name.equals(preset.name, ignoreCase = true)
                    Box(
                        modifier = Modifier
                            .width(146.dp)
                            .ferricPressableScale(0.96f)
                            .ferricGlassSurface(
                                palette = palette,
                                cornerRadius = palette.cornerRadiusDp,
                                accentGlow = if (selected) palette.accent else Color.Unspecified,
                                fallbackColor = palette.elevated,
                            )
                            .clickable { onApplyPreset(preset.name) },
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(preset.swatchBg),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(preset.swatchAccent),
                                )
                            }
                            Text(preset.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                            Text(preset.tagline, style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                        }
                    }
                }
                }
            }

            // Custom Photo Background (live backdrop refracted through Liquid Glass across all tabs)
            item(key = "ts_custom_bg") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = palette.cornerRadiusDp,
                        fallbackColor = palette.elevated,
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Custom Background Photo", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                        Text(
                            if (customBgImagePath != null) "Active across app · refracts through Liquid Glass" else "Use your own photo behind Ferric & Liquid Glass",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                    }
                    Text(
                        if (customBgImagePath != null) "Photo" else "Adaptive",
                        color = palette.accent,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (customBgImagePath != null) {
                    val thumbShape = RoundedCornerShape(16.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Portrait phone-proportion live preview matching exact screen framing 1:1
                        Box(
                            modifier = Modifier
                                .width(104.dp)
                                .height(196.dp)
                                .clip(thumbShape)
                                .border(1.dp, palette.border, thumbShape)
                                .clickable(onClick = onOpenCustomBgFraming),
                        ) {
                            FerricCustomPhotoBackdrop(
                                imagePath = customBgImagePath,
                                dim = draftBgDim,
                                blur = draftBgBlur,
                                scale = draftBgScale,
                                offsetX = draftBgOffsetX,
                                offsetY = draftBgOffsetY,
                                isLight = palette.isLight,
                                maxBlurDp = 18f,
                                thumbnailMode = true,
                            )
                            Text(
                                String.format(Locale.US, "%.2fx", draftBgScale),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0x99000000))
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    (context.applicationContext as? dev.livelydesk.ferric.FerricApp)?.suppressNextResumeSplash()
                                    bgPhotoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                                border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.65f)),
                            ) {
                                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp), tint = palette.accent)
                                Spacer(Modifier.width(6.dp))
                                Text("Change Photo", color = palette.textPrimary)
                            }
                            OutlinedButton(
                                onClick = onOpenCustomBgFraming,
                                modifier = Modifier.fillMaxWidth(),
                                border = BorderStroke(1.dp, palette.border),
                            ) {
                                Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(16.dp), tint = palette.accent)
                                Spacer(Modifier.width(6.dp))
                                Text("Pinch & Drag", color = palette.textPrimary)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        draftBgScale = 1.0f
                                        draftBgOffsetX = 0.0f
                                        draftBgOffsetY = 0.0f
                                        onUpdateCustomBgStyle(draftBgDim, draftBgBlur, 1.0f, 0.0f, 0.0f)
                                    },
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, palette.border),
                                ) {
                                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp), tint = palette.textSecondary)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Reset", color = palette.textSecondary)
                                }
                                OutlinedButton(
                                    onClick = onClearCustomBgPhoto,
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, palette.border),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(15.dp), tint = palette.textSecondary)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Remove", color = palette.textSecondary)
                                }
                            }
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            (context.applicationContext as? dev.livelydesk.ferric.FerricApp)?.suppressNextResumeSplash()
                            bgPhotoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.65f)),
                    ) {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp), tint = palette.accent)
                        Spacer(Modifier.width(6.dp))
                        Text("Choose Photo", color = palette.textPrimary)
                    }
                }
                if (customBgImagePath != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Photo Zoom (<1x Full Fit)", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
                        Text(String.format(Locale.US, "%.2fx", draftBgScale), color = palette.accent, style = MaterialTheme.typography.labelSmall)
                    }
                    FerricSlimSlider(
                        value = draftBgScale,
                        onValueChange = { next ->
                            draggingBgStyle = true
                            draftBgScale = next
                            dispatchLiveBgPreview(draftBgDim, draftBgBlur, next, draftBgOffsetX, draftBgOffsetY)
                        },
                        onValueChangeFinished = {
                            draggingBgStyle = false
                            onUpdateCustomBgStyle(draftBgDim, draftBgBlur, draftBgScale, draftBgOffsetX, draftBgOffsetY)
                        },
                        valueRange = 0.5f..3.0f,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Horizontal Position", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
                        Text("${(draftBgOffsetX * 100).toInt()}%", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                    }
                    FerricSlimSlider(
                        value = draftBgOffsetX,
                        onValueChange = { next ->
                            draggingBgStyle = true
                            draftBgOffsetX = next
                            dispatchLiveBgPreview(draftBgDim, draftBgBlur, draftBgScale, next, draftBgOffsetY)
                        },
                        onValueChangeFinished = {
                            draggingBgStyle = false
                            onUpdateCustomBgStyle(draftBgDim, draftBgBlur, draftBgScale, draftBgOffsetX, draftBgOffsetY)
                        },
                        valueRange = -1.0f..1.0f,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Vertical Position", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
                        Text("${(draftBgOffsetY * 100).toInt()}%", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                    }
                    FerricSlimSlider(
                        value = draftBgOffsetY,
                        onValueChange = { next ->
                            draggingBgStyle = true
                            draftBgOffsetY = next
                            dispatchLiveBgPreview(draftBgDim, draftBgBlur, draftBgScale, draftBgOffsetX, next)
                        },
                        onValueChangeFinished = {
                            draggingBgStyle = false
                            onUpdateCustomBgStyle(draftBgDim, draftBgBlur, draftBgScale, draftBgOffsetX, draftBgOffsetY)
                        },
                        valueRange = -1.0f..1.0f,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Backdrop Dim", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
                        Text("${(draftBgDim * 100).toInt()}%", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                    }
                    FerricSlimSlider(
                        value = draftBgDim,
                        onValueChange = { next ->
                            draggingBgStyle = true
                            draftBgDim = next
                            dispatchLiveBgPreview(next, draftBgBlur, draftBgScale, draftBgOffsetX, draftBgOffsetY)
                        },
                        onValueChangeFinished = {
                            draggingBgStyle = false
                            onUpdateCustomBgStyle(draftBgDim, draftBgBlur, draftBgScale, draftBgOffsetX, draftBgOffsetY)
                        },
                        valueRange = 0f..0.85f,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Backdrop Blur", style = MaterialTheme.typography.labelLarge, color = palette.textPrimary)
                        Text("${(draftBgBlur * 100).toInt()}%", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                    }
                    FerricSlimSlider(
                        value = draftBgBlur,
                        onValueChange = { next ->
                            draggingBgStyle = true
                            draftBgBlur = next
                            dispatchLiveBgPreview(draftBgDim, next, draftBgScale, draftBgOffsetX, draftBgOffsetY)
                        },
                        onValueChangeFinished = {
                            draggingBgStyle = false
                            onUpdateCustomBgStyle(draftBgDim, draftBgBlur, draftBgScale, draftBgOffsetX, draftBgOffsetY)
                        },
                        valueRange = 0f..1.0f,
                    )
                }
            }
            }

            if (themeConfig != null) {
                // Seasonal Ambient Effects placed right below Theme Presets for immediate visibility & live preview
                item(key = "ts_seasonal") {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val seasonKey = remember { resolveSeasonalAmbientEffect(currentCalendarMonth1To12()) }
                val activeAmbLabel = if (themeConfig.ambientEffect == "auto") {
                    "Auto · ${ambientEffectLabel(seasonKey)}"
                } else {
                    ambientEffectLabel(themeConfig.ambientEffect)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Seasonal Ambient Effects", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text(activeAmbLabel, color = palette.accent, style = MaterialTheme.typography.labelSmall)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(AMBIENT_EFFECTS, key = { it.first }) { (key, label) ->
                        FerricChoicePill(
                            label = label,
                            selected = themeConfig.ambientEffect == key,
                            onClick = { onUpdateTheme(themeConfig.copy(ambientEffect = key)) },
                        )
                    }
                }
                val previewShape = RoundedCornerShape(palette.cornerRadiusDp)
                val previewStageBrush = remember(palette.isLight, palette.canvas, palette.accent) {
                    if (palette.isLight) {
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFFE7EFFA), Color(0xFFF4EFE6)),
                        )
                    } else {
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFF090E1B), Color(0xFF121C30)),
                        )
                    }
                }
                val previewLedges = remember { SeasonalLedgeRegistry(initialFill = 0.78f) }
                androidx.compose.runtime.CompositionLocalProvider(LocalSeasonalLedges provides previewLedges) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(128.dp)
                            .clip(previewShape)
                            .background(previewStageBrush)
                            .border(1.dp, palette.border, previewShape),
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    if (palette.isLight) Color.White.copy(alpha = 0.84f)
                                    else Color(0xFF141926).copy(alpha = 0.88f),
                                )
                                .border(1.dp, palette.border, RoundedCornerShape(18.dp))
                                .reportSeasonalLedge("preview_pill", cornerRadius = 18.dp)
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        ) {
                            Column {
                                Text(
                                    "Live Seasonal Preview · Tap or rub pill",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.textPrimary,
                                )
                                Text(
                                    text = formatSeasonalPreviewSubtitle(activeAmbLabel, draftAmbIntensity, draftAmbSpeed),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                        SeasonalAmbientOverlay(
                            effectSetting = themeConfig.ambientEffect,
                            intensity = draftAmbIntensity,
                            speed = draftAmbSpeed,
                            isLightSurface = palette.isLight,
                            accentColor = palette.accent,
                            maxParticles = 14,
                            ledgeRegistry = previewLedges,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Particle Intensity", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text("${(draftAmbIntensity * 100).toInt()}%", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                }
                FerricSlimSlider(
                    value = draftAmbIntensity,
                    onValueChange = { next ->
                        draggingAmbInt = true
                        draftAmbIntensity = next
                        dispatchLiveThemePreview(themeConfig.copy(ambientIntensity = next))
                    },
                    onValueChangeFinished = {
                        draggingAmbInt = false
                        onUpdateTheme(themeConfig.copy(ambientIntensity = draftAmbIntensity))
                    },
                    valueRange = 0.15f..1.0f,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Particle Speed", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text(String.format(Locale.US, "%.1fx", draftAmbSpeed), color = palette.accent, style = MaterialTheme.typography.labelSmall)
                }
                FerricSlimSlider(
                    value = draftAmbSpeed,
                    onValueChange = { next ->
                        draggingAmbSpd = true
                        draftAmbSpeed = next
                        dispatchLiveThemePreview(themeConfig.copy(ambientSpeed = next))
                    },
                    onValueChangeFinished = {
                        draggingAmbSpd = false
                        onUpdateTheme(themeConfig.copy(ambientSpeed = draftAmbSpeed))
                    },
                    valueRange = 0.4f..1.8f,
                )
                }
                }

                item(key = "ts_layout_font") {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Full Player Layout", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(PLAYER_LAYOUTS, key = { it.first }) { (key, label) ->
                        FerricChoicePill(
                            label = label,
                            selected = themeConfig.playerLayout == key,
                            onClick = { onUpdateTheme(themeConfig.copy(playerLayout = key)) },
                        )
                    }
                }

                Text("UI Font Family", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(UI_FONTS, key = { it }) { font ->
                        val isSelected = themeConfig.fontFamily.equals(font, ignoreCase = true) ||
                            (font == "DM Sans" && themeConfig.fontFamily.equals("Inter", ignoreCase = true)) ||
                            (font == "Figtree" && themeConfig.fontFamily.equals("Plus Jakarta Sans", ignoreCase = true))
                        FerricChoicePill(
                            label = font,
                            selected = isSelected,
                            onClick = { onUpdateTheme(themeConfig.copy(fontFamily = font)) },
                        )
                    }
                }

                ThemeToggleRow("Editorial Typography Mode", themeConfig.editorialMode) {
                    onUpdateTheme(themeConfig.copy(editorialMode = it))
                }
                ThemeToggleRow("Adaptive Artwork Accent (WCAG AA)", themeConfig.adaptiveAlbumArt) {
                    onUpdateTheme(themeConfig.copy(adaptiveAlbumArt = it))
                }
                ThemeToggleRow("CoverShade Dynamic Glass Tint", themeConfig.adaptiveAcrylicTint) {
                    onUpdateTheme(themeConfig.copy(adaptiveAcrylicTint = it))
                }
                }
                }

                item(key = "ts_sliders_preview") {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Glass Frost Opacity", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text("${(draftOpacity * 100).toInt()}%", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                }
                FerricSlimSlider(
                    value = draftOpacity,
                    onValueChange = { next ->
                        draggingOpacity = true
                        draftOpacity = next
                        dispatchLiveThemePreview(themeConfig.copy(acrylicOpacity = next))
                    },
                    onValueChangeFinished = {
                        draggingOpacity = false
                        onUpdateTheme(themeConfig.copy(acrylicOpacity = draftOpacity))
                    },
                    valueRange = 0.15f..0.95f,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Card Corner Radius", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text("${draftRadius.toInt()} dp", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                }
                FerricSlimSlider(
                    value = draftRadius,
                    onValueChange = { next ->
                        draggingRadius = true
                        draftRadius = next
                        dispatchLiveThemePreview(themeConfig.copy(cornerRadiusPx = next))
                    },
                    onValueChangeFinished = {
                        draggingRadius = false
                        onUpdateTheme(themeConfig.copy(cornerRadiusPx = draftRadius))
                    },
                    valueRange = 0f..28f,
                )

                // Live tactile preview reflecting active Font, Corner Radius, Accent, and Frost Opacity
                // locally at 120 FPS (zero whole-app recomposition or global RenderEffect rebuild while dragging)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .ferricGlassSurface(
                            palette = palette,
                            cornerRadius = draftRadius.dp,
                            accentGlow = palette.accent,
                            fallbackColor = palette.glassTint.copy(alpha = (draftOpacity * 0.90f).coerceIn(0.14f, 0.92f)),
                            anchorAlphaOverride = (draftOpacity * 0.56f).coerceIn(0.10f, 0.60f),
                        ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Live Surface Preview",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                            )
                            Text(
                                text = "${themeConfig.fontFamily} · ${draftRadius.toInt()}dp radius · ${(draftOpacity * 100).toInt()}% frost",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape((draftRadius * 0.7f).coerceIn(0f, 18f).dp),
                            color = palette.accent,
                        ) {
                            val chipInk = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
                            Text(
                                text = if (themeConfig.editorialMode) "Serif" else "Sans",
                                style = MaterialTheme.typography.labelLarge,
                                color = chipInk,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onImportThemeJson,
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Upload, contentDescription = null, tint = palette.textPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("Import JSON", color = palette.textPrimary)
                    }
                    OutlinedButton(
                        onClick = onExportThemeJson,
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, tint = palette.textPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("Export JSON", color = palette.textPrimary)
                    }
                }
                }
                }
            }

            item(key = "ts_bottom_spacer") {
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

@Composable
private fun ThemeToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalFerricPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = palette.textPrimary)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = palette.accent),
        )
    }
}
