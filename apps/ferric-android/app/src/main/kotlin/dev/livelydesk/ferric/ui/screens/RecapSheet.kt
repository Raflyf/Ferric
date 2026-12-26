package dev.livelydesk.ferric.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.blockUnderlyingTouches
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import dev.livelydesk.ferric.util.RecapPosterRenderer
import kotlinx.coroutines.launch
import uniffi.ferric_mobile_ffi.FfiAnnualRecap
import java.util.Calendar

private val MONTH_LABELS = listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")
private val MONTH_NAMES = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecapSheet(
    recap: FfiAnnualRecap?,
    selectedYear: Int,
    onSelectYear: (Int) -> Unit,
    onSaveTopPlaylist: (Int) -> Unit,
    onSyncHistory: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val pagerState = rememberPagerState(pageCount = { 10 })
    var quizRevealed by remember(selectedYear) { mutableStateOf(false) }

    LaunchedEffect(selectedYear) {
        onSelectYear(selectedYear)
    }

    val slideBg = remember(palette.canvas, palette.accent) {
        Brush.verticalGradient(
            listOf(
                Color(0xFF07080D),
                Color(0xFF10131F),
                palette.accent.copy(alpha = 0.24f),
            ),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockUnderlyingTouches()
            .background(slideBg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Story progress indicators
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (i in 0 until 10) {
                    val active = i <= pagerState.currentPage
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (active) palette.accent else Color.White.copy(alpha = 0.20f)),
                    )
                }
            }

            // Header bar with year selector + close
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onSelectYear((selectedYear - 1).coerceAtLeast(2020)) }) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous year", tint = Color.White)
                    }
                    Text(
                        text = "Year in Sound · $selectedYear",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    IconButton(
                        onClick = { onSelectYear((selectedYear + 1).coerceAtMost(currentYear)) },
                        enabled = selectedYear < currentYear,
                    ) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = "Next year",
                            tint = if (selectedYear < currentYear) Color.White else Color.White.copy(alpha = 0.35f),
                        )
                    }
                }
                Row {
                    IconButton(onClick = onSyncHistory) {
                        Icon(Icons.Rounded.Sync, contentDescription = "Sync history", tint = Color.White)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close recap", tint = Color.White)
                    }
                }
            }

            if (recap == null || recap.totalPlays.toLong() == 0L) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Your $selectedYear story is waiting",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Play songs for 30s+ across Android and Desktop to unlock your complete Wrapped-style recap.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFB8BCCB),
                    )
                    Spacer(Modifier.height(20.dp))
                    OutlinedButton(onClick = onSyncHistory) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("Sync from Paired Desktop", color = Color.White)
                    }
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { page ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        when (page) {
                            0 -> OverviewSlide(recap, palette.accent)
                            1 -> TopSongQuizSlide(recap, quizRevealed, palette.accent) { quizRevealed = true }
                            2 -> TopSongsSlide(recap, palette.accent) { onSaveTopPlaylist(recap.year) }
                            3 -> TopArtistsSlide(recap, palette.accent)
                            4 -> ArtistSprintSlide(recap, palette.accent)
                            5 -> TopAlbumsSlide(recap, palette.accent)
                            6 -> MonthlyPulseSlide(recap, palette.accent)
                            7 -> ErasSlide(recap, palette.accent)
                            8 -> ClubAndDiscoverySlide(recap, palette.accent)
                            else -> StreaksAndShareSlide(recap, palette.accent) {
                                scope.launch {
                                    RecapPosterRenderer.shareRecapPoster(context, recap, palette.accent.toArgb())
                                        .onFailure { err -> onToast("Share failed: ${err.message}") }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom navigation row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            pagerState.animateScrollToPage((pagerState.currentPage - 1).coerceAtLeast(0))
                        }
                    },
                    enabled = pagerState.currentPage > 0,
                ) {
                    Text("Back", color = Color.White)
                }
                Text(
                    text = "${pagerState.currentPage + 1} / 10",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFFB8BCCB),
                )
                val accentInk = if (palette.accent.luminance() > 0.45f) Color.Black else Color.White
                Button(
                    onClick = {
                        if (pagerState.currentPage >= 9) {
                            onDismiss()
                        } else {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                ) {
                    Text(if (pagerState.currentPage >= 9) "Done" else "Next", color = accentInk)
                }
            }
        }
    }
}

@Composable
private fun OverviewSlide(recap: FfiAnnualRecap, accent: Color) {
    val days = recap.totalDaysTenths.toFloat() / 10f
    Text("YOUR YEAR IN SOUND", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(12.dp))
    Text("${recap.totalMinutes}", style = MaterialTheme.typography.displayLarge, color = Color.White, fontWeight = FontWeight.Bold)
    Text("minutes listened in ${recap.year}", style = MaterialTheme.typography.headlineSmall, color = Color(0xFFD2D6E4))
    Spacer(Modifier.height(22.dp))
    Text(
        String.format(java.util.Locale.US, "That's %.1f full days of sound across %d plays.", days, recap.totalPlays.toLong()),
        style = MaterialTheme.typography.bodyLarge,
        color = Color(0xFFB8BCCB),
    )
    Spacer(Modifier.height(12.dp))
    Text(
        "${recap.uniqueTracks} unique songs  ·  ${recap.uniqueArtists} artists  ·  ${recap.uniqueAlbums} albums",
        style = MaterialTheme.typography.bodyMedium,
        color = Color(0xFF9EA4B8),
    )
    recap.prevYearMinutes?.let { prev ->
        Spacer(Modifier.height(12.dp))
        Text("Previous year: $prev minutes", style = MaterialTheme.typography.labelLarge, color = accent)
    }
}

@Composable
private fun TopSongQuizSlide(
    recap: FfiAnnualRecap,
    revealed: Boolean,
    accent: Color,
    onReveal: () -> Unit,
) {
    val top = recap.topTracks.firstOrNull()
    Text("TOP SONG QUIZ", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(14.dp))
    if (top == null) {
        Text("No top song yet.", style = MaterialTheme.typography.headlineSmall, color = Color.White)
        return
    }
    if (!revealed) {
        Text("Which track by ${top.artist} ruled your ${recap.year}?", style = MaterialTheme.typography.headlineMedium, color = Color.White)
        Spacer(Modifier.height(24.dp))
        val ink = if (accent.luminance() > 0.45f) Color.Black else Color.White
        Button(onClick = onReveal, colors = ButtonDefaults.buttonColors(containerColor = accent)) {
            Text("Reveal #1 Song", color = ink)
        }
    } else {
        Text(top.title, style = MaterialTheme.typography.displaySmall, color = Color.White, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(top.artist, style = MaterialTheme.typography.headlineSmall, color = accent)
        Spacer(Modifier.height(14.dp))
        Text("Played ${top.plays} times (${top.listenedMs.toLong() / 60_000L} minutes).", style = MaterialTheme.typography.bodyLarge, color = Color(0xFFD2D6E4))
    }
}

@Composable
private fun TopSongsSlide(recap: FfiAnnualRecap, accent: Color, onSavePlaylist: () -> Unit) {
    Text("YOUR TOP SONGS", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(14.dp))
    recap.topTracks.take(5).forEachIndexed { idx, t ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("${idx + 1}. ${t.title}", style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1)
                Text(t.artist, style = MaterialTheme.typography.bodySmall, color = Color(0xFF9EA4B8), maxLines = 1)
            }
            Text("${t.plays}x", style = MaterialTheme.typography.labelLarge, color = accent)
        }
    }
    if (recap.topTracks.isNotEmpty()) {
        Spacer(Modifier.height(18.dp))
        val ink = if (accent.luminance() > 0.45f) Color.Black else Color.White
        Button(onClick = onSavePlaylist, colors = ButtonDefaults.buttonColors(containerColor = accent)) {
            Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = ink)
            Spacer(Modifier.width(8.dp))
            Text("Save ${recap.year} Top Songs Playlist", color = ink)
        }
    }
}

@Composable
private fun TopArtistsSlide(recap: FfiAnnualRecap, accent: Color) {
    Text("TOP ARTISTS & LOYALTY", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(14.dp))
    val maxP = recap.topArtists.maxOfOrNull { it.plays.toLong() }?.coerceAtLeast(1L) ?: 1L
    recap.topArtists.take(5).forEachIndexed { idx, a ->
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${idx + 1}. ${a.artist}",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text("${a.plays} plays · ${a.longestStreakDays}d", style = MaterialTheme.typography.labelSmall, color = accent, maxLines = 1)
            }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { (a.plays.toFloat() / maxP.toFloat()).coerceIn(0.05f, 1f) },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = accent,
                trackColor = Color.White.copy(alpha = 0.14f),
            )
        }
    }
}

@Composable
private fun ArtistSprintSlide(recap: FfiAnnualRecap, accent: Color) {
    val artist = recap.topArtists.firstOrNull()
    Text("12-MONTH ARTIST SPRINT", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(10.dp))
    if (artist == null) {
        Text("Keep listening to chart your monthly artist sprint.", style = MaterialTheme.typography.bodyLarge, color = Color.White)
        return
    }
    Text(artist.artist, style = MaterialTheme.typography.headlineMedium, color = Color.White, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(22.dp))
    val maxM = artist.monthlyPlays.maxOfOrNull { it.toLong() }?.coerceAtLeast(1L) ?: 1L
    Row(
        modifier = Modifier.fillMaxWidth().height(160.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        artist.monthlyPlays.take(12).forEachIndexed { idx, count ->
            val frac = (count.toFloat() / maxM.toFloat()).coerceIn(0.05f, 1f)
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(frac * 0.85f)
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(if (count.toLong() > 0L) accent else Color.White.copy(alpha = 0.12f)),
                )
                Spacer(Modifier.height(4.dp))
                Text(MONTH_LABELS[idx], style = MaterialTheme.typography.labelSmall, color = Color(0xFF9EA4B8))
            }
        }
    }
}

@Composable
private fun TopAlbumsSlide(recap: FfiAnnualRecap, accent: Color) {
    Text("TOP ALBUMS", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(14.dp))
    if (recap.topAlbums.isEmpty()) {
        Text("Album breakdowns appear as metadata is recorded.", style = MaterialTheme.typography.bodyLarge, color = Color(0xFFB8BCCB))
        return
    }
    recap.topAlbums.take(5).forEachIndexed { idx, al ->
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
            Text("${idx + 1}. ${al.album}", style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1)
            Text("${al.artist}  ·  ${al.plays} plays", style = MaterialTheme.typography.bodySmall, color = Color(0xFF9EA4B8), maxLines = 1)
        }
    }
}

@Composable
private fun MonthlyPulseSlide(recap: FfiAnnualRecap, accent: Color) {
    val peakMonthIdx = (recap.peakMonth.toInt() - 1).coerceIn(0, 11)
    val peakMonthLabel = if (recap.peakMonth.toInt() in 1..12) MONTH_NAMES[peakMonthIdx] else "—"
    Text("LISTENING PERSONA & PULSE", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(10.dp))
    Text(recap.personaName, style = MaterialTheme.typography.headlineLarge, color = Color.White, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Text(recap.personaTagline, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFD2D6E4))
    Spacer(Modifier.height(18.dp))
    val maxM = recap.monthlyMinutes.maxOfOrNull { it.toLong() }?.coerceAtLeast(1L) ?: 1L
    Row(
        modifier = Modifier.fillMaxWidth().height(120.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        recap.monthlyMinutes.take(12).forEachIndexed { idx, mins ->
            val frac = (mins.toFloat() / maxM.toFloat()).coerceIn(0.05f, 1f)
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(frac * 0.8f)
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(if (idx == peakMonthIdx) accent else Color.White.copy(alpha = 0.25f)),
                )
                Spacer(Modifier.height(3.dp))
                Text(MONTH_LABELS[idx], style = MaterialTheme.typography.labelSmall, color = Color(0xFF9EA4B8))
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    val peakHourText = String.format(java.util.Locale.US, "%02d:00", recap.peakHour.toInt())
    Text(
        "Peak month: $peakMonthLabel  ·  Peak hour: $peakHourText  ·  Weekday ${recap.weekdayPlays} vs Weekend ${recap.weekendPlays}",
        style = MaterialTheme.typography.bodySmall,
        color = Color(0xFF9EA4B8),
    )
}

@Composable
private fun ErasSlide(recap: FfiAnnualRecap, accent: Color) {
    val palette = LocalFerricPalette.current
    Text("YOUR SOUND ERAS", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(14.dp))
    if (recap.eras.isEmpty()) {
        Text("Keep listening across more months to unlock your musical eras.", style = MaterialTheme.typography.bodyLarge, color = Color(0xFFB8BCCB))
        return
    }
    recap.eras.forEach { era ->
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .ferricGlassSurface(palette = palette, cornerRadius = 16.dp, fallbackColor = Color.White.copy(alpha = 0.08f)),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("${era.label}  ·  ${era.monthRange}", style = MaterialTheme.typography.labelSmall, color = accent)
                Spacer(Modifier.height(4.dp))
                val eraHeadline = if (era.topTrackTitle.isNotBlank()) {
                    "${era.topArtist} — ${era.topTrackTitle}"
                } else {
                    era.topArtist
                }
                Text(eraHeadline, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${era.vibeTagline} (${era.plays} plays)", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB8BCCB))
            }
        }
    }
}

@Composable
private fun ClubAndDiscoverySlide(recap: FfiAnnualRecap, accent: Color) {
    Text("WRAPPED CLUB", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(10.dp))
    Text(recap.clubName, style = MaterialTheme.typography.headlineLarge, color = Color.White, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Text(recap.clubTagline, style = MaterialTheme.typography.bodyLarge, color = Color(0xFFD2D6E4))
    Spacer(Modifier.height(24.dp))
    Text("Replay vs Discovery", style = MaterialTheme.typography.titleMedium, color = Color.White)
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)),
    ) {
        val repW = (recap.replayPct.toFloat() / 100f).coerceIn(0.05f, 0.95f)
        Box(modifier = Modifier.weight(repW).fillMaxHeight().background(accent))
        Box(modifier = Modifier.weight(1f - repW).fillMaxHeight().background(Color.White.copy(alpha = 0.25f)))
    }
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Replay ${recap.replayPct}%", style = MaterialTheme.typography.labelLarge, color = accent)
        Text("Discovery ${recap.discoveryPct}%", style = MaterialTheme.typography.labelLarge, color = Color(0xFFD2D6E4))
    }
}

@Composable
private fun StreaksAndShareSlide(
    recap: FfiAnnualRecap,
    accent: Color,
    onSharePoster: () -> Unit,
) {
    Text("STREAKS & DEVICE MIX", style = MaterialTheme.typography.labelLarge, color = accent)
    Spacer(Modifier.height(12.dp))
    Text("Longest streak: ${recap.longestStreakDays} days", style = MaterialTheme.typography.headlineMedium, color = Color.White, fontWeight = FontWeight.Bold)
    Text("Current streak: ${recap.currentStreakDays} days  ·  Active days: ${recap.activeDays}", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFD2D6E4))
    if (recap.biggestDayDate.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Text("Biggest day: ${recap.biggestDayDate} (${recap.biggestDayMinutes} min)", style = MaterialTheme.typography.bodyMedium, color = accent)
    }
    Spacer(Modifier.height(18.dp))
    if (recap.deviceMix.isNotEmpty()) {
        Text("Where you listened", style = MaterialTheme.typography.titleMedium, color = Color.White)
        Spacer(Modifier.height(6.dp))
        recap.deviceMix.forEach { dev ->
            Text("${dev.deviceLabel}: ${dev.plays} plays (${dev.listenedMs.toLong() / 60_000L} min)", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFB8BCCB))
        }
    }
    Spacer(Modifier.height(26.dp))
    val ink = if (accent.luminance() > 0.45f) Color.Black else Color.White
    Button(onClick = onSharePoster, colors = ButtonDefaults.buttonColors(containerColor = accent)) {
        Icon(Icons.Rounded.Share, contentDescription = null, tint = ink)
        Spacer(Modifier.width(8.dp))
        Text("Share Recap Poster (PNG)", color = ink)
    }
}
