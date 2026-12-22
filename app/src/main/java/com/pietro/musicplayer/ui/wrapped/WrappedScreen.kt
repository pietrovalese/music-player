package com.pietro.musicplayer.ui.wrapped

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pietro.musicplayer.R
import com.pietro.musicplayer.domain.recommendation.StatsPreviewRange
import com.pietro.musicplayer.domain.recommendation.WrappedAvailability
import com.pietro.musicplayer.domain.recommendation.WrappedFunFact
import com.pietro.musicplayer.domain.recommendation.WrappedStats
import com.pietro.musicplayer.ui.library.CollectionDestination
import com.pietro.musicplayer.ui.library.LibraryViewModel
import com.pietro.musicplayer.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val STORY_SLIDE_COUNT = 8
private const val STORY_SLIDE_DURATION_MS = 7_500L

@Composable
fun WrappedScreen(
    viewModel: LibraryViewModel,
    availability: WrappedAvailability,
    isActive: Boolean = true,
    startInStoryMode: Boolean,
    onStoryModeConsumed: () -> Unit,
    onSelectPreviewRange: (StatsPreviewRange) -> Unit = {},
    onOpenCollection: (CollectionDestination) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val stats by viewModel.wrappedStats.collectAsState()

    var showStory by remember { mutableStateOf(false) }
    var playlistSavedFeedback by remember { mutableStateOf(false) }

    val (headerTitle, periodLabel, periodSubtitle) = when (availability) {
        is WrappedAvailability.Monthly -> Triple(
            availability.title,
            availability.periodLabel,
            "Il riepilogo degli ascolti di ${availability.periodLabel}"
        )
        is WrappedAvailability.Yearly -> Triple(
            availability.title,
            availability.periodLabel,
            "Il tuo intero anno musicale in sintesi (${availability.periodLabel})"
        )
        is WrappedAvailability.LivePreview -> Triple(
            availability.title,
            availability.periodLabel,
            "Anteprima in tempo reale dei tuoi ascolti (${availability.periodLabel})"
        )
        WrappedAvailability.Hidden -> Triple("Wrapped", "", "")
    }

    val auraColors = remember(stats.musicAuraColors) {
        stats.musicAuraColors.map { Color(it) }.ifEmpty {
            listOf(Color(0xFF450AF5), SpotifyGreen)
        }
    }

    BackHandler(enabled = isActive && !showStory, onBack = onDismiss)

    LaunchedEffect(startInStoryMode) {
        if (startInStoryMode) {
            showStory = true
            onStoryModeConsumed()
        }
    }

    val touchBlockerModifier = if (isActive) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = {}
        )
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(touchBlockerModifier)
            .background(SpotifyBlack)
            .systemBarsPadding()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            // ─── Header ───────────────────────────────────────────────────────
            item(key = "wrapped_header", contentType = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(auraColors.first().copy(alpha = 0.65f), SpotifyBlack)
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Indietro",
                                tint = SpotifyWhite
                            )
                        }
                        Image(
                            painter = painterResource(id = R.drawable.spotify_logo),
                            contentDescription = "Spotify",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            headerTitle,
                            style = MaterialTheme.typography.titleLarge,
                            color = SpotifyWhite,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        periodSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = SpotifyLightGrey,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                    if (availability is WrappedAvailability.LivePreview) {
                        Spacer(Modifier.height(12.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            items(StatsPreviewRange.entries, key = { it.name }) { range ->
                                val selected = availability.range == range
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (selected) SpotifyGreen else SpotifyMedGrey,
                                    modifier = Modifier.clickable { onSelectPreviewRange(range) }
                                ) {
                                    Text(
                                        text = range.label,
                                        color = if (selected) SpotifyBlack else SpotifyWhite,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ─── Hero Card Animata Avvio Storia Wrapped ──────────────────────
            item(key = "wrapped_hero", contentType = "hero") {
                val heroPulse = rememberInfiniteTransition(label = "hero_pulse")
                val buttonScale by heroPulse.animateFloat(
                    initialValue = 1f,
                    targetValue = 1.03f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1400, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "hero_btn_scale"
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    auraColors.first(),
                                    auraColors.getOrElse(1) { Color(0xFFE8115B) },
                                    Color(0xFF191414)
                                )
                            )
                        )
                        .clickable { showStory = true }
                ) {
                    AnimatedAuraCanvas(
                        colors = auraColors,
                        modifier = Modifier.matchParentSize()
                    )
                    Column(modifier = Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                color = SpotifyBlack.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    "STORIA INTERATTIVA • $STORY_SLIDE_COUNT SLIDE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SpotifyWhite,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            AnimatedEqualizerBars(
                                color = SpotifyWhite,
                                barCount = 4,
                                modifier = Modifier.height(18.dp)
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Rivivi la tua musica",
                            style = MaterialTheme.typography.headlineMedium,
                            color = SpotifyWhite
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Minuti, aura sonora, abitudini orarie, streak, epoca musicale e curiosità personalizzate.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SpotifyWhite.copy(alpha = 0.92f)
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = { showStory = true },
                            colors = ButtonDefaults.buttonColors(containerColor = SpotifyWhite),
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.graphicsLayer {
                                scaleX = buttonScale
                                scaleY = buttonScale
                            }
                        ) {
                            Icon(Icons.Default.PlayArrow, null, tint = SpotifyBlack)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Guarda la Storia Wrapped",
                                color = SpotifyBlack,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // ─── Griglia 6 Statistiche Chiave ─────────────────────────────────
            item(key = "wrapped_stats_grid", contentType = "stats_grid") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AnimatedStatTile(
                            targetValue = stats.totalMinutes,
                            label = "Minuti ascoltati",
                            accent = SpotifyGreen,
                            modifier = Modifier.weight(1f)
                        )
                        AnimatedStatTile(
                            targetValue = stats.totalPlays.toLong(),
                            label = "Riproduzioni",
                            accent = Color(0xFF7358FF),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AnimatedStatTile(
                            targetValue = stats.activeDays.toLong(),
                            label = "Giorni attivi",
                            accent = Color(0xFF0D73EC),
                            modifier = Modifier.weight(1f)
                        )
                        AnimatedStatTile(
                            targetValue = stats.longestStreakDays.toLong(),
                            suffix = if (stats.longestStreakDays == 1) "g" else "gg",
                            label = "Streak record",
                            accent = Color(0xFFE8115B),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AnimatedStatTile(
                            targetValue = stats.uniqueArtistsExplored.toLong(),
                            label = "Artisti unici",
                            accent = Color(0xFFFB8500),
                            modifier = Modifier.weight(1f)
                        )
                        AnimatedStatTile(
                            targetValue = stats.diversityScore.toLong(),
                            suffix = "/100",
                            label = "Indice varietà",
                            accent = Color(0xFF00E5FF),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // ─── Aura Musicale, Personalità & Epoca ───────────────────────────
            item(key = "wrapped_aura_personality", contentType = "personality") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    auraColors.first().copy(alpha = 0.28f),
                                    SpotifyDarkGrey
                                )
                            )
                        )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "LA TUA AURA MUSICALE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = auraColors.first()
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    stats.musicAuraLabel.ifBlank { "Spettro Smeraldo" },
                                    style = MaterialTheme.typography.titleLarge,
                                    color = SpotifyWhite
                                )
                            }
                            AuraOrbPreview(colors = auraColors, size = 46.dp)
                        }
                        if (stats.funTimeComparison.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stats.funTimeComparison,
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyWhite.copy(alpha = 0.85f)
                            )
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            thickness = 0.5.dp,
                            color = SpotifyElevatedGrey
                        )

                        Text(
                            "PERSONALITÀ D'ASCOLTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = SpotifyGreen
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stats.personalityTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = SpotifyWhite
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stats.personalityDescription,
                            style = MaterialTheme.typography.bodySmall,
                            color = SpotifyLightGrey
                        )

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            thickness = 0.5.dp,
                            color = SpotifyElevatedGrey
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "EPOCA SONORA",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFB8500)
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    stats.eraBadge.ifBlank { "Esploratore Senza Tempo" },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = SpotifyWhite
                                )
                                val eraDetail = when {
                                    stats.dominantDecade != null && stats.averageReleaseYear != null ->
                                        "${stats.dominantDecade} • Anno medio ${stats.averageReleaseYear}"
                                    else -> "Brani di ogni epoca nella tua raccolta"
                                }
                                Text(
                                    eraDetail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SpotifyLightGrey
                                )
                            }
                            if (stats.averageCompletionPercent > 0) {
                                Surface(
                                    color = SpotifyBlack.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text(
                                            "${stats.averageCompletionPercent}%",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = SpotifyGreen,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            "Fedeltà",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SpotifyLightGrey
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ─── Insight & Curiosità ──────────────────────────────────────────
            if (stats.funFacts.isNotEmpty()) {
                item(key = "sec_fun_facts", contentType = "section") {
                    Text(
                        "Insight & Curiosità",
                        style = MaterialTheme.typography.titleLarge,
                        color = SpotifyWhite,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
                items(
                    count = stats.funFacts.size,
                    key = { idx -> "fact_${idx}_${stats.funFacts[idx].tag}" },
                    contentType = { "fun_fact" }
                ) { index ->
                    val fact = stats.funFacts[index]
                    FunFactCard(
                        fact = fact,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)
                    )
                }
            }

            // ─── Il Tuo Ritmo (Settimana + Ore) ───────────────────────────────
            if (stats.weekdayDistribution.isNotEmpty()) {
                item(key = "sec_rhythm", contentType = "rhythm_card") {
                    Text(
                        "Il Tuo Ritmo",
                        style = MaterialTheme.typography.titleLarge,
                        color = SpotifyWhite,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        color = SpotifyDarkGrey,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "ASCOLTI PER GIORNO",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SpotifyGreen
                                )
                                if (stats.favoriteWeekday.isNotBlank()) {
                                    Text(
                                        "Top: ${stats.favoriteWeekday}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = SpotifyWhite
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            WeekdayBarChart(
                                days = stats.weekdayDistribution,
                                barColor = SpotifyGreen,
                                animKey = stats.totalPlays
                            )

                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 14.dp),
                                thickness = 0.5.dp,
                                color = SpotifyElevatedGrey
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    stats.peakPeriodTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = SpotifyWhite
                                )
                                stats.peakHour?.let { hour ->
                                    Text(
                                        "Picco alle ${hour.toString().padStart(2, '0')}:00",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color(0xFFE8115B)
                                    )
                                }
                            }
                            Text(
                                stats.peakPeriodSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey
                            )
                            Spacer(Modifier.height(10.dp))
                            stats.timeOfDayDistribution.forEachIndexed { idx, slot ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${slot.label} (${slot.rangeLabel})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SpotifyWhite,
                                        modifier = Modifier.width(120.dp)
                                    )
                                    Box(modifier = Modifier.weight(1f)) {
                                        AnimatedBarFill(
                                            targetFraction = slot.percentage,
                                            key = "slot_dash_${stats.totalPlays}_$idx",
                                            delayMillis = idx * 80,
                                            color = SpotifyCardColors[idx % SpotifyCardColors.size],
                                            height = 7.dp
                                        )
                                    }
                                    Text(
                                        "${(slot.percentage * 100).roundToInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SpotifyLightGrey,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.width(40.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ─── Top Artisti ──────────────────────────────────────────────────
            if (stats.topArtists.isNotEmpty()) {
                item(key = "sec_top_artists", contentType = "section") {
                    Text(
                        "Top Artisti",
                        style = MaterialTheme.typography.titleLarge,
                        color = SpotifyWhite,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
                items(
                    count = stats.topArtists.size,
                    key = { idx -> "ta_${stats.topArtists[idx].name}" },
                    contentType = { "top_artist_row" }
                ) { index ->
                    val artist = stats.topArtists[index]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onOpenCollection(CollectionDestination.ArtistDetail(artist.name))
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "#${index + 1}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (index == 0) SpotifyGreen else SpotifyLightGrey,
                            modifier = Modifier.width(34.dp)
                        )
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(SpotifyMedGrey),
                            contentAlignment = Alignment.Center
                        ) {
                            if (artist.artworkUri != null) {
                                AsyncImage(
                                    model = artist.artworkUri,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text(
                                    artist.name.firstOrNull()?.uppercase() ?: "?",
                                    color = SpotifyWhite,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                artist.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (artist.playCount > 0) {
                                    "${artist.playCount} ascolti • ${artist.minutesListened} min"
                                } else {
                                    "${artist.songCount} brani in libreria"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey
                            )
                        }
                        if (index == 0 && stats.topArtistFanBadge.isNotBlank()) {
                            Surface(
                                color = SpotifyGreen.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    stats.topArtistFanBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SpotifyGreen,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }

            // ─── Top Brani + Salva Playlist ───────────────────────────────────
            if (stats.topSongs.isNotEmpty()) {
                item(key = "sec_top_songs", contentType = "section") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Top Brani",
                            style = MaterialTheme.typography.titleLarge,
                            color = SpotifyWhite
                        )
                        TextButton(
                            onClick = {
                                viewModel.saveWrappedTopSongsAsPlaylist()
                                playlistSavedFeedback = true
                            }
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.PlaylistAdd,
                                contentDescription = null,
                                tint = SpotifyGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (playlistSavedFeedback) "Playlist salvata!" else "Salva playlist",
                                color = SpotifyGreen,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
                val topSongList = stats.topSongs.map { it.song }
                items(
                    count = stats.topSongs.size,
                    key = { idx -> "ts_${stats.topSongs[idx].song.id}" },
                    contentType = { "top_song_row" }
                ) { index ->
                    val stat = stats.topSongs[index]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.playSong(stat.song, topSongList, headerTitle)
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "#${index + 1}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (index == 0) SpotifyGreen else SpotifyLightGrey,
                            modifier = Modifier.width(34.dp)
                        )
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(SpotifyMedGrey),
                            contentAlignment = Alignment.Center
                        ) {
                            if (stat.song.albumArtUri != null) {
                                AsyncImage(
                                    model = stat.song.albumArtUri,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Default.MusicNote, null, tint = SpotifyLightGrey)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stat.song.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (stat.playCount > 0) {
                                    "${stat.song.artist} • ${stat.playCount} ascolti"
                                } else {
                                    stat.song.artist
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // ─── Top Album ────────────────────────────────────────────────────
            if (stats.topAlbums.isNotEmpty()) {
                item(key = "sec_top_albums", contentType = "section") {
                    Text(
                        "Top Album",
                        style = MaterialTheme.typography.titleLarge,
                        color = SpotifyWhite,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
                items(
                    count = stats.topAlbums.size,
                    key = { idx -> "tal_${idx}_${stats.topAlbums[idx].name}" },
                    contentType = { "top_album_row" }
                ) { index ->
                    val album = stats.topAlbums[index]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onOpenCollection(CollectionDestination.ArtistDetail(album.artist))
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "#${index + 1}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (index == 0) Color(0xFF0D73EC) else SpotifyLightGrey,
                            modifier = Modifier.width(34.dp)
                        )
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(SpotifyMedGrey),
                            contentAlignment = Alignment.Center
                        ) {
                            if (album.artworkUri != null) {
                                AsyncImage(
                                    model = album.artworkUri,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Default.Album, null, tint = SpotifyLightGrey)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                album.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (album.playCount > 0) {
                                    "${album.artist} • ${album.playCount} ascolti (${album.minutesListened} min)"
                                } else {
                                    album.artist
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // ─── Top Generi ───────────────────────────────────────────────────
            if (stats.topGenres.isNotEmpty()) {
                item(key = "sec_top_genres", contentType = "section") {
                    Text(
                        "Top Generi",
                        style = MaterialTheme.typography.titleLarge,
                        color = SpotifyWhite,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
                items(
                    count = stats.topGenres.size,
                    key = { idx -> "tg_${stats.topGenres[idx].name}" },
                    contentType = { "top_genre_row" }
                ) { index ->
                    val genre = stats.topGenres[index]
                    val barColor = SpotifyCardColors[index % SpotifyCardColors.size]
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onOpenCollection(CollectionDestination.GenreDetail(genre.name))
                            }
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(genre.name, style = MaterialTheme.typography.bodyMedium, color = SpotifyWhite)
                            Text(
                                "${(genre.percentage * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = SpotifyLightGrey
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        AnimatedBarFill(
                            targetFraction = genre.percentage.coerceIn(0.05f, 1f),
                            key = "genre_dash_${stats.totalPlays}_${genre.name}",
                            delayMillis = index * 90,
                            color = barColor,
                            height = 8.dp
                        )
                    }
                }
            }

            // ─── Bottone Condividi ────────────────────────────────────────────
            item(key = "wrapped_share_btn", contentType = "button") {
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = { shareWrappedSummary(context, stats, periodLabel) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(Icons.Default.Share, null, tint = SpotifyBlack)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Condividi il tuo Wrapped",
                        color = SpotifyBlack,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (showStory) {
            WrappedStoryOverlay(
                stats = stats,
                periodLabel = periodLabel,
                playlistSaved = playlistSavedFeedback,
                onSavePlaylist = {
                    viewModel.saveWrappedTopSongsAsPlaylist()
                    playlistSavedFeedback = true
                },
                onPlayTopSongs = {
                    val songs = stats.topSongs.map { it.song }
                    if (songs.isNotEmpty()) {
                        viewModel.playSong(songs.first(), songs, headerTitle)
                        showStory = false
                    }
                },
                onShare = { shareWrappedSummary(context, stats, periodLabel) },
                onClose = { showStory = false }
            )
        }
    }
}

// ─── Componenti Animati Riutilizzabili ────────────────────────────────────────

@Composable
private fun AnimatedAuraCanvas(
    colors: List<Color>,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "aura_canvas")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aura_phase"
    )
    val ringRotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aura_ring_rotation"
    )

    val c1 = colors.getOrElse(0) { Color(0xFF450AF5) }
    val c2 = colors.getOrElse(1) { SpotifyGreen }
    val c3 = colors.getOrElse(2) { Color(0xFFE8115B) }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val orb1Center = Offset(
            x = w * (0.25f + 0.14f * cos(phase)),
            y = h * (0.28f + 0.12f * sin(phase))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(c1.copy(alpha = 0.34f), Color.Transparent),
                center = orb1Center,
                radius = w * 0.65f
            ),
            radius = w * 0.65f,
            center = orb1Center
        )

        val orb2Center = Offset(
            x = w * (0.76f + 0.14f * sin(phase * 1.2f)),
            y = h * (0.68f + 0.12f * cos(phase * 0.9f))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(c2.copy(alpha = 0.28f), Color.Transparent),
                center = orb2Center,
                radius = w * 0.60f
            ),
            radius = w * 0.60f,
            center = orb2Center
        )

        val orb3Center = Offset(
            x = w * (0.50f + 0.18f * cos(phase + 2f)),
            y = h * (0.48f + 0.15f * sin(phase + 1.2f))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(c3.copy(alpha = 0.20f), Color.Transparent),
                center = orb3Center,
                radius = w * 0.55f
            ),
            radius = w * 0.55f,
            center = orb3Center
        )

        rotate(degrees = ringRotation) {
            drawCircle(
                color = SpotifyWhite.copy(alpha = 0.06f),
                radius = minOf(w, h) * 0.42f,
                style = Stroke(width = 2.dp.toPx())
            )
            drawCircle(
                color = c2.copy(alpha = 0.08f),
                radius = minOf(w, h) * 0.30f,
                style = Stroke(width = 1.5.dp.toPx())
            )
        }
    }
}

@Composable
private fun StaggeredReveal(
    key: Any,
    delayMillis: Int = 0,
    content: @Composable () -> Unit
) {
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        if (delayMillis > 0) delay(delayMillis.toLong())
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 460, easing = FastOutSlowInEasing)
        )
    }
    Box(
        modifier = Modifier.graphicsLayer {
            val v = progress.value
            alpha = v
            translationY = (1f - v) * 44f
            val scale = 0.94f + (0.06f * v)
            scaleX = scale
            scaleY = scale
        }
    ) {
        content()
    }
}

@Composable
private fun AnimatedCounterText(
    targetValue: Long,
    key: Any,
    suffix: String = "",
    color: Color,
    style: TextStyle,
    fontSize: TextUnit? = null,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    durationMillis: Int = 900
) {
    val anim = remember(key, targetValue) { Animatable(0f) }
    LaunchedEffect(key, targetValue) {
        anim.snapTo(0f)
        anim.animateTo(
            targetValue = targetValue.toFloat(),
            animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing)
        )
    }
    val displayNum = anim.value.roundToInt().toLong().coerceAtLeast(0L)
    Text(
        text = "$displayNum$suffix",
        color = color,
        style = style,
        fontSize = fontSize ?: style.fontSize,
        fontWeight = fontWeight ?: style.fontWeight,
        textAlign = textAlign
    )
}

@Composable
private fun AnimatedEqualizerBars(
    color: Color,
    barCount: Int = 5,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "eq_bars")
    val fractions = List(barCount) { index ->
        val duration = 420 + (index * 110)
        val fraction by infinite.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = duration, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "eq_$index"
        )
        fraction
    }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        fractions.forEach { frac ->
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight(frac)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

@Composable
private fun AnimatedBarFill(
    targetFraction: Float,
    key: Any,
    delayMillis: Int = 0,
    color: Color,
    height: Dp = 8.dp,
    trackColor: Color = SpotifyWhite.copy(alpha = 0.14f)
) {
    val anim = remember(key, targetFraction) { Animatable(0f) }
    LaunchedEffect(key, targetFraction) {
        anim.snapTo(0f)
        if (delayMillis > 0) delay(delayMillis.toLong())
        anim.animateTo(
            targetValue = targetFraction.coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing)
        )
    }
    LinearProgressIndicator(
        progress = { anim.value },
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(height / 2)),
        color = color,
        trackColor = trackColor
    )
}

@Composable
private fun AuraOrbPreview(
    colors: List<Color>,
    size: Dp
) {
    val infinite = rememberInfiniteTransition(label = "aura_orb_preview")
    val angle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 8_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aura_orb_spin"
    )
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer { rotationZ = angle }
            .clip(CircleShape)
            .background(
                Brush.sweepGradient(
                    colors = (colors + colors.first()).map { it.copy(alpha = 0.95f) }
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(size * 0.45f)
                .clip(CircleShape)
                .background(SpotifyBlack.copy(alpha = 0.35f))
        )
    }
}

@Composable
private fun AnimatedStatTile(
    targetValue: Long,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    suffix: String = ""
) {
    Surface(
        modifier = modifier,
        color = SpotifyDarkGrey,
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            AnimatedCounterText(
                targetValue = targetValue,
                key = "${label}_$targetValue",
                suffix = suffix,
                style = MaterialTheme.typography.headlineMedium,
                color = accent
            )
            Spacer(Modifier.height(4.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = SpotifyLightGrey
            )
        }
    }
}

@Composable
private fun FunFactCard(
    fact: WrappedFunFact,
    modifier: Modifier = Modifier
) {
    val accent = Color(fact.accentColor)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = SpotifyDarkGrey,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(44.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    fact.tag,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    fact.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = SpotifyWhite
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    fact.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = SpotifyLightGrey
                )
            }
        }
    }
}

@Composable
private fun WeekdayBarChart(
    days: List<com.pietro.musicplayer.domain.recommendation.WeekdayStat>,
    barColor: Color,
    animKey: Any
) {
    val maxDay = days.maxByOrNull { it.playCount }?.shortLabel
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        days.forEachIndexed { idx, stat ->
            val animFrac = remember(animKey, stat.ratio) { Animatable(0f) }
            LaunchedEffect(animKey, stat.ratio) {
                animFrac.snapTo(0f)
                delay((idx * 55).toLong())
                animFrac.animateTo(
                    targetValue = if (stat.playCount > 0) stat.ratio.coerceIn(0.14f, 1f) else 0.08f,
                    animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
                )
            }
            val isPeak = stat.playCount > 0 && stat.shortLabel == maxDay
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom
            ) {
                if (stat.playCount > 0) {
                    Text(
                        "${stat.playCount}",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = if (isPeak) barColor else SpotifyLightGrey
                    )
                    Spacer(Modifier.height(3.dp))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.58f)
                        .height(54.dp),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(animFrac.value)
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(
                                if (isPeak) barColor
                                else barColor.copy(alpha = if (stat.playCount > 0) 0.55f else 0.18f)
                            )
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    stat.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isPeak) SpotifyWhite else SpotifyLightGrey,
                    fontWeight = if (isPeak) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

// ─── Storia Interattiva Wrapped (8 Slide con Press-to-Pause) ─────────────────

@Composable
private fun WrappedStoryOverlay(
    stats: WrappedStats,
    periodLabel: String,
    playlistSaved: Boolean,
    onSavePlaylist: () -> Unit,
    onPlayTopSongs: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)

    var currentSlide by remember { mutableIntStateOf(0) }
    var movingForward by remember { mutableStateOf(true) }
    var isPaused by remember { mutableStateOf(false) }
    val slideProgress = remember { Animatable(0f) }
    var lastSlideAnimated by remember { mutableIntStateOf(-1) }

    LaunchedEffect(currentSlide, isPaused) {
        if (lastSlideAnimated != currentSlide) {
            lastSlideAnimated = currentSlide
            slideProgress.snapTo(0f)
        }
        if (isPaused) {
            slideProgress.stop()
        } else {
            val remaining = (1f - slideProgress.value).coerceIn(0f, 1f)
            val remainingMs = (remaining * STORY_SLIDE_DURATION_MS)
                .roundToInt()
                .coerceAtLeast(150)
            slideProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = remainingMs, easing = LinearEasing)
            )
            if (currentSlide < STORY_SLIDE_COUNT - 1) {
                movingForward = true
                currentSlide += 1
            }
        }
    }

    val slidePaletteTop = listOf(
        Color(0xFF450AF5),
        Color(0xFF0D73EC),
        Color(0xFF7358FF),
        Color(0xFFE8115B),
        Color(0xFF148A08),
        Color(0xFFBC5900),
        Color(0xFF9D4EDD),
        Color(0xFF1ED760)
    )
    val slidePaletteMid = listOf(
        Color(0xFF1ED760),
        Color(0xFF00E5FF),
        Color(0xFFE8115B),
        Color(0xFFFF6B9D),
        Color(0xFF1ED760),
        Color(0xFFFB8500),
        Color(0xFFE8115B),
        Color(0xFF7358FF)
    )

    val topColor by animateColorAsState(
        targetValue = slidePaletteTop[currentSlide % slidePaletteTop.size],
        animationSpec = tween(durationMillis = 650),
        label = "story_top_color"
    )
    val midColor by animateColorAsState(
        targetValue = slidePaletteMid[currentSlide % slidePaletteMid.size],
        animationSpec = tween(durationMillis = 650),
        label = "story_mid_color"
    )
    val auraColors = remember(stats.musicAuraColors) {
        stats.musicAuraColors.map { Color(it) }.ifEmpty { listOf(topColor, midColor) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(topColor, Color(0xFF141414), SpotifyBlack)
                )
            )
            .pointerInput(currentSlide) {
                detectTapGestures(
                    onPress = {
                        isPaused = true
                        tryAwaitRelease()
                        isPaused = false
                    },
                    onTap = { offset ->
                        if (offset.x < size.width * 0.30f) {
                            if (currentSlide > 0) {
                                movingForward = false
                                currentSlide -= 1
                            }
                        } else {
                            if (currentSlide < STORY_SLIDE_COUNT - 1) {
                                movingForward = true
                                currentSlide += 1
                            }
                        }
                    }
                )
            }
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        AnimatedAuraCanvas(
            colors = listOf(topColor, midColor, auraColors.first()),
            modifier = Modifier.fillMaxSize()
        )

        Column(modifier = Modifier.fillMaxSize()) {
            // ─── Barre di avanzamento ─────────────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                for (i in 0 until STORY_SLIDE_COUNT) {
                    val progress = when {
                        i < currentSlide -> 1f
                        i == currentSlide -> slideProgress.value
                        else -> 0f
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = SpotifyWhite,
                        trackColor = SpotifyWhite.copy(alpha = 0.28f)
                    )
                }
            }

            // ─── Header Storia ────────────────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "WRAPPED • ${periodLabel.uppercase()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = SpotifyWhite.copy(alpha = 0.9f)
                    )
                    if (isPaused) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = SpotifyBlack.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    Icons.Default.Pause,
                                    contentDescription = null,
                                    tint = SpotifyWhite,
                                    modifier = Modifier.size(11.dp)
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    "PAUSA",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 9.sp,
                                    color = SpotifyWhite
                                )
                            }
                        }
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Chiudi", tint = SpotifyWhite)
                }
            }

            Spacer(Modifier.height(10.dp))

            // ─── Contenuto Slide con Transizione Direzionale ─────────────────
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = currentSlide,
                    transitionSpec = {
                        val sign = if (movingForward) 1 else -1
                        (slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { sign * it / 3 } +
                            fadeIn(tween(300)) +
                            scaleIn(initialScale = 0.96f, animationSpec = tween(340))) togetherWith
                            (slideOutHorizontally(tween(260)) { -sign * it / 4 } + fadeOut(tween(220)))
                    },
                    label = "wrapped_story_slide"
                ) { slide ->
                    when (slide) {
                        0 -> SlideMinutesImpact(stats, slide)
                        1 -> SlideListeningRhythm(stats, slide)
                        2 -> SlideAuraAndGenres(stats, auraColors, slide)
                        3 -> SlideTopArtistSpotlight(stats, slide)
                        4 -> SlideTopSongAndObsession(
                            stats = stats,
                            slideKey = slide,
                            playlistSaved = playlistSaved,
                            onSavePlaylist = onSavePlaylist
                        )
                        5 -> SlideAlbumsAndEra(stats, slide)
                        6 -> SlidePersonalityAndFunFacts(stats, slide)
                        else -> SlideSummaryCard(
                            stats = stats,
                            periodLabel = periodLabel,
                            onShare = onShare,
                            onPlayTopSongs = onPlayTopSongs
                        )
                    }
                }
            }

            Text(
                text = if (currentSlide < STORY_SLIDE_COUNT - 1) {
                    "Tocca a destra per continuare • Tieni premuto per pausa • ${currentSlide + 1}/$STORY_SLIDE_COUNT"
                } else {
                    "Tocca a sinistra per tornare indietro • $STORY_SLIDE_COUNT/$STORY_SLIDE_COUNT"
                },
                style = MaterialTheme.typography.bodySmall,
                color = SpotifyWhite.copy(alpha = 0.65f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
        }
    }
}

@Composable
private fun SlideMinutesImpact(stats: WrappedStats, slideKey: Int) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StaggeredReveal(key = "s0_eq_$slideKey", delayMillis = 60) {
            AnimatedEqualizerBars(
                color = SpotifyGreen,
                barCount = 6,
                modifier = Modifier.height(34.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        StaggeredReveal(key = "s0_t_$slideKey", delayMillis = 120) {
            Text(
                "La tua colonna sonora vale",
                style = MaterialTheme.typography.titleLarge,
                color = SpotifyWhite.copy(alpha = 0.9f),
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(8.dp))
        AnimatedCounterText(
            targetValue = stats.totalMinutes,
            key = "s0_min_$slideKey",
            color = SpotifyGreen,
            style = MaterialTheme.typography.displayLarge,
            fontSize = 68.sp,
            fontWeight = FontWeight.Black,
            durationMillis = 1_100
        )
        Text(
            "minuti di musica (${String.format(java.util.Locale.getDefault(), "%.1f", stats.totalHours)} ore)",
            style = MaterialTheme.typography.titleMedium,
            color = SpotifyWhite
        )
        Spacer(Modifier.height(16.dp))
        if (stats.funTimeComparison.isNotBlank()) {
            StaggeredReveal(key = "s0_cmp_$slideKey", delayMillis = 280) {
                Surface(
                    color = SpotifyBlack.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, SpotifyGreen.copy(alpha = 0.4f))
                ) {
                    Text(
                        stats.funTimeComparison,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpotifyWhite,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        StaggeredReveal(key = "s0_chips_$slideKey", delayMillis = 420) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StoryMiniChip(
                    value = "${stats.totalPlays}",
                    label = "Ascolti",
                    modifier = Modifier.weight(1f)
                )
                StoryMiniChip(
                    value = "${stats.uniqueSongsExplored}",
                    label = "Brani unici",
                    modifier = Modifier.weight(1f)
                )
                StoryMiniChip(
                    value = "${stats.uniqueArtistsExplored}",
                    label = "Artisti",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SlideListeningRhythm(stats: WrappedStats, slideKey: Int) {
    Column(modifier = Modifier.fillMaxWidth()) {
        StaggeredReveal(key = "s1_h_$slideKey", delayMillis = 60) {
            Column {
                Text(
                    "IL TUO RITMO SETTIMANALE",
                    style = MaterialTheme.typography.labelSmall,
                    color = SpotifyGreen
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (stats.favoriteWeekday.isNotBlank()) {
                        "Il ${stats.favoriteWeekday} non ti ferma nessuno"
                    } else {
                        "Quando entra in gioco la tua musica"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    color = SpotifyWhite
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        StaggeredReveal(key = "s1_week_$slideKey", delayMillis = 180) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.46f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    WeekdayBarChart(
                        days = stats.weekdayDistribution,
                        barColor = Color(0xFF00E5FF),
                        animKey = "story_week_$slideKey"
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        StaggeredReveal(key = "s1_time_$slideKey", delayMillis = 320) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.46f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Schedule,
                            contentDescription = null,
                            tint = Color(0xFF00E5FF),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stats.peakPeriodTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = SpotifyWhite
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    stats.timeOfDayDistribution.forEachIndexed { idx, slot ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                slot.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyWhite,
                                modifier = Modifier.width(84.dp)
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                AnimatedBarFill(
                                    targetFraction = slot.percentage,
                                    key = "s1_slot_${slideKey}_$idx",
                                    delayMillis = 360 + idx * 70,
                                    color = SpotifyCardColors[idx % SpotifyCardColors.size],
                                    height = 7.dp
                                )
                            }
                            Text(
                                "${(slot.percentage * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = SpotifyLightGrey,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(38.dp)
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        StaggeredReveal(key = "s1_streak_$slideKey", delayMillis = 460) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = SpotifyBlack.copy(alpha = 0.48f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.LocalFireDepartment,
                            contentDescription = null,
                            tint = Color(0xFFFB8500),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                "${stats.longestStreakDays} giorni",
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyWhite
                            )
                            Text(
                                "Streak record",
                                style = MaterialTheme.typography.labelSmall,
                                color = SpotifyLightGrey
                            )
                        }
                    }
                }
                if (stats.peakDayLabel.isNotBlank()) {
                    Surface(
                        color = SpotifyBlack.copy(alpha = 0.48f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                "${stats.peakDayLabel} • ${stats.peakDayPlays} play",
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "Giorno più intenso (${stats.peakDayMinutes} min)",
                                style = MaterialTheme.typography.labelSmall,
                                color = SpotifyLightGrey,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideAuraAndGenres(
    stats: WrappedStats,
    auraColors: List<Color>,
    slideKey: Int
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StaggeredReveal(key = "s2_orb_$slideKey", delayMillis = 60) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                AuraOrbPreview(colors = auraColors, size = 68.dp)
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "LA TUA AURA SONORA",
                        style = MaterialTheme.typography.labelSmall,
                        color = SpotifyGreen
                    )
                    Text(
                        stats.musicAuraLabel.ifBlank { "Spettro Smeraldo" },
                        style = MaterialTheme.typography.headlineMedium,
                        color = SpotifyWhite
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        StaggeredReveal(key = "s2_genres_$slideKey", delayMillis = 200) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.45f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "TOP GENERI DEL PERIODO",
                        style = MaterialTheme.typography.labelSmall,
                        color = SpotifyWhite.copy(alpha = 0.8f)
                    )
                    Spacer(Modifier.height(12.dp))
                    if (stats.topGenres.isEmpty()) {
                        Text(
                            "Premi il tasto sync in Home per arricchire i generi dei tuoi brani da MusicBrainz e iTunes.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SpotifyLightGrey
                        )
                    } else {
                        stats.topGenres.forEachIndexed { idx, genre ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(genre.name, color = SpotifyWhite, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${(genre.percentage * 100).roundToInt()}%",
                                    color = SpotifyLightGrey,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            AnimatedBarFill(
                                targetFraction = genre.percentage.coerceIn(0.06f, 1f),
                                key = "s2_g_${slideKey}_${genre.name}",
                                delayMillis = 260 + idx * 90,
                                color = SpotifyCardColors[idx % SpotifyCardColors.size],
                                height = 8.dp
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        StaggeredReveal(key = "s2_div_$slideKey", delayMillis = 420) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.48f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "INDICE DI VARIETÀ MUSICALE",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF00E5FF)
                        )
                        Text(
                            "Mix di artisti, brani e generi diversi esplorati",
                            style = MaterialTheme.typography.bodySmall,
                            color = SpotifyLightGrey
                        )
                    }
                    AnimatedCounterText(
                        targetValue = stats.diversityScore.toLong(),
                        key = "s2_div_val_$slideKey",
                        suffix = "/100",
                        color = SpotifyWhite,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black
                    )
                }
            }
        }
    }
}

@Composable
private fun SlideTopArtistSpotlight(stats: WrappedStats, slideKey: Int) {
    val top = stats.topArtists.firstOrNull()
    val pulse = rememberInfiniteTransition(label = "artist_halo")
    val haloScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "artist_halo_scale"
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StaggeredReveal(key = "s3_title_$slideKey", delayMillis = 60) {
            Text(
                "Il tuo artista #1",
                style = MaterialTheme.typography.titleLarge,
                color = SpotifyWhite.copy(alpha = 0.92f)
            )
        }
        Spacer(Modifier.height(16.dp))
        if (top != null) {
            StaggeredReveal(key = "s3_img_$slideKey", delayMillis = 140) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(146.dp)
                            .graphicsLayer {
                                scaleX = haloScale
                                scaleY = haloScale
                            }
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(Color(0xFFE8115B).copy(alpha = 0.55f), Color.Transparent)
                                )
                            )
                    )
                    Box(
                        modifier = Modifier
                            .size(126.dp)
                            .clip(CircleShape)
                            .background(SpotifyMedGrey),
                        contentAlignment = Alignment.Center
                    ) {
                        if (top.artworkUri != null) {
                            AsyncImage(
                                model = top.artworkUri,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                top.name.firstOrNull()?.uppercase() ?: "?",
                                fontSize = 44.sp,
                                fontWeight = FontWeight.Black,
                                color = SpotifyWhite
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            StaggeredReveal(key = "s3_name_$slideKey", delayMillis = 230) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        top.name,
                        style = MaterialTheme.typography.headlineMedium,
                        color = SpotifyWhite,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        if (top.playCount > 0) "${top.playCount} ascolti • ${top.minutesListened} min"
                        else "${top.songCount} brani in libreria",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpotifyWhite.copy(alpha = 0.85f)
                    )
                    if (stats.topArtistFanBadge.isNotBlank() && stats.topArtistSharePercent > 0) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = SpotifyGreen.copy(alpha = 0.24f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, SpotifyGreen.copy(alpha = 0.6f))
                        ) {
                            Text(
                                "${stats.topArtistFanBadge} • ${stats.topArtistSharePercent}% dei tuoi ascolti",
                                style = MaterialTheme.typography.labelMedium,
                                color = SpotifyGreen,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        StaggeredReveal(key = "s3_list_$slideKey", delayMillis = 340) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.44f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "CLASSIFICA TOP 5 ARTISTI",
                        style = MaterialTheme.typography.labelSmall,
                        color = SpotifyWhite.copy(alpha = 0.8f)
                    )
                    Spacer(Modifier.height(8.dp))
                    stats.topArtists.forEachIndexed { idx, artist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${idx + 1}. ${artist.name}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Medium,
                                color = SpotifyWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                if (artist.playCount > 0) "${artist.playCount} play" else "${artist.songCount} brani",
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideTopSongAndObsession(
    stats: WrappedStats,
    slideKey: Int,
    playlistSaved: Boolean,
    onSavePlaylist: () -> Unit
) {
    val top = stats.topSongs.firstOrNull()
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StaggeredReveal(key = "s4_t_$slideKey", delayMillis = 60) {
            Text(
                "Il tuo brano #1",
                style = MaterialTheme.typography.titleLarge,
                color = SpotifyWhite.copy(alpha = 0.9f)
            )
        }
        Spacer(Modifier.height(12.dp))
        if (top != null) {
            StaggeredReveal(key = "s4_art_$slideKey", delayMillis = 140) {
                Box(
                    modifier = Modifier
                        .size(124.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(SpotifyMedGrey),
                    contentAlignment = Alignment.Center
                ) {
                    if (top.song.albumArtUri != null) {
                        AsyncImage(
                            model = top.song.albumArtUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Default.MusicNote, null, tint = SpotifyLightGrey, modifier = Modifier.size(46.dp))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            StaggeredReveal(key = "s4_meta_$slideKey", delayMillis = 220) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        top.song.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = SpotifyWhite,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (top.playCount > 0) "${top.song.artist} • ${top.playCount} ascolti" else top.song.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpotifyWhite.copy(alpha = 0.85f)
                    )
                }
            }
        }

        if (stats.mostRepeatedDaySongTitle != null && stats.mostRepeatedDayCount >= 2) {
            Spacer(Modifier.height(10.dp))
            StaggeredReveal(key = "s4_obs_$slideKey", delayMillis = 300) {
                Surface(
                    color = SpotifyGreen.copy(alpha = 0.22f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Ossessione record: \"${stats.mostRepeatedDaySongTitle}\" ascoltata ${stats.mostRepeatedDayCount} volte in un solo giorno!",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpotifyWhite,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        StaggeredReveal(key = "s4_list_$slideKey", delayMillis = 360) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.44f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        "CLASSIFICA TOP 5 BRANI",
                        style = MaterialTheme.typography.labelSmall,
                        color = SpotifyWhite.copy(alpha = 0.8f)
                    )
                    Spacer(Modifier.height(6.dp))
                    stats.topSongs.forEachIndexed { idx, stat ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${idx + 1}. ${stat.song.title}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SpotifyWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                stat.song.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        if (stats.topSongs.isNotEmpty()) {
            Button(
                onClick = onSavePlaylist,
                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                shape = RoundedCornerShape(24.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null, tint = SpotifyBlack)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (playlistSaved) "Playlist salvata!" else "Salva Playlist Top Brani",
                    color = SpotifyBlack,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun SlideAlbumsAndEra(stats: WrappedStats, slideKey: Int) {
    Column(modifier = Modifier.fillMaxWidth()) {
        StaggeredReveal(key = "s5_era_$slideKey", delayMillis = 60) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.48f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, Color(0xFFFB8500).copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "LA TUA EPOCA MUSICALE",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFB8500)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stats.eraBadge.ifBlank { "Esploratore Senza Tempo" },
                        style = MaterialTheme.typography.headlineSmall,
                        color = SpotifyWhite
                    )
                    Spacer(Modifier.height(4.dp))
                    val eraDesc = when {
                        stats.dominantDecade != null && stats.averageReleaseYear != null ->
                            "Decennio dominante: ${stats.dominantDecade} • Anno medio ${stats.averageReleaseYear}"
                        else -> "Mix trasversale di epoche diverse"
                    }
                    Text(
                        eraDesc,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpotifyLightGrey
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        StaggeredReveal(key = "s5_albums_$slideKey", delayMillis = 220) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.46f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "TOP ALBUM",
                        style = MaterialTheme.typography.labelSmall,
                        color = SpotifyWhite.copy(alpha = 0.8f)
                    )
                    Spacer(Modifier.height(10.dp))
                    if (stats.topAlbums.isEmpty()) {
                        Text(
                            "Aggiorna i metadati dalla Home per scoprire gli album più ascoltati.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SpotifyLightGrey
                        )
                    } else {
                        stats.topAlbums.forEachIndexed { idx, album ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(SpotifyMedGrey),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (album.artworkUri != null) {
                                        AsyncImage(
                                            model = album.artworkUri,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(Icons.Default.Album, null, tint = SpotifyLightGrey)
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${idx + 1}. ${album.name}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = SpotifyWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        if (album.playCount > 0) "${album.artist} • ${album.playCount} ascolti"
                                        else album.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SpotifyLightGrey,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        StaggeredReveal(key = "s5_cov_$slideKey", delayMillis = 360) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StoryMiniChip(
                    value = "${stats.libraryCoveragePercent}%",
                    label = "Libreria esplorata",
                    modifier = Modifier.weight(1f)
                )
                StoryMiniChip(
                    value = "${stats.averageCompletionPercent}%",
                    label = "Completamento medio",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SlidePersonalityAndFunFacts(stats: WrappedStats, slideKey: Int) {
    Column(modifier = Modifier.fillMaxWidth()) {
        StaggeredReveal(key = "s6_pers_$slideKey", delayMillis = 60) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.5f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, SpotifyGreen.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = SpotifyGreen,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "PERSONALITÀ D'ASCOLTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = SpotifyGreen
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stats.personalityTitle,
                        style = MaterialTheme.typography.headlineSmall,
                        color = SpotifyWhite
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stats.personalityDescription,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpotifyLightGrey
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        stats.funFacts.take(3).forEachIndexed { idx, fact ->
            StaggeredReveal(key = "s6_f_${slideKey}_$idx", delayMillis = 200 + idx * 120) {
                FunFactCard(
                    fact = fact,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun SlideSummaryCard(
    stats: WrappedStats,
    periodLabel: String,
    onShare: () -> Unit,
    onPlayTopSongs: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StaggeredReveal(key = "s7_poster", delayMillis = 80) {
            Surface(
                color = SpotifyBlack.copy(alpha = 0.84f),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(2.dp, SpotifyGreen),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = R.drawable.spotify_logo),
                                contentDescription = "Spotify",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "WRAPPED ${periodLabel.uppercase()}",
                                style = MaterialTheme.typography.labelLarge,
                                color = SpotifyGreen
                            )
                        }
                        Text(
                            stats.musicAuraLabel.ifBlank { stats.personalityTitle },
                            style = MaterialTheme.typography.labelMedium,
                            color = SpotifyLightGrey
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "${stats.totalMinutes} MINUTI ASCOLTATI",
                        style = MaterialTheme.typography.headlineMedium,
                        color = SpotifyWhite
                    )
                    Text(
                        "${stats.personalityTitle} • Streak ${stats.longestStreakDays} gg • Varietà ${stats.diversityScore}/100",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpotifyLightGrey
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("TOP ARTISTI", style = MaterialTheme.typography.labelSmall, color = SpotifyGreen)
                            Spacer(Modifier.height(6.dp))
                            stats.topArtists.forEachIndexed { idx, a ->
                                Text(
                                    "${idx + 1}. ${a.name}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SpotifyWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("TOP BRANI", style = MaterialTheme.typography.labelSmall, color = SpotifyGreen)
                            Spacer(Modifier.height(6.dp))
                            stats.topSongs.forEachIndexed { idx, s ->
                                Text(
                                    "${idx + 1}. ${s.song.title}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SpotifyWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onShare,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
            shape = RoundedCornerShape(24.dp)
        ) {
            Icon(Icons.Default.Share, null, tint = SpotifyBlack)
            Spacer(Modifier.width(8.dp))
            Text("Condividi Wrapped", color = SpotifyBlack, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onPlayTopSongs,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, SpotifyWhite.copy(alpha = 0.6f))
        ) {
            Icon(Icons.Default.PlayArrow, null, tint = SpotifyWhite)
            Spacer(Modifier.width(8.dp))
            Text("Ascolta i tuoi Top Brani", color = SpotifyWhite, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun StoryMiniChip(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = SpotifyBlack.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                color = SpotifyWhite,
                fontWeight = FontWeight.Bold
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = SpotifyLightGrey,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun shareWrappedSummary(
    context: Context,
    stats: WrappedStats,
    periodLabel: String
) {
    val topArtist = stats.topArtists.firstOrNull()?.name ?: "N/D"
    val topSong = stats.topSongs.firstOrNull()?.song?.let { "${it.title} - ${it.artist}" } ?: "N/D"
    val topGenre = stats.topGenres.firstOrNull()?.name ?: "Vari"

    val summary = buildString {
        appendLine("Il mio Spotify Wrapped ($periodLabel)")
        appendLine("Minuti ascoltati: ${stats.totalMinutes} (${stats.totalPlays} riproduzioni • Streak ${stats.longestStreakDays} gg)")
        appendLine("Aura Musicale: ${stats.musicAuraLabel} • Personalità: ${stats.personalityTitle}")
        if (stats.dominantDecade != null) {
            appendLine("Epoca: ${stats.eraBadge} (${stats.dominantDecade})")
        }
        appendLine("Artista #1: $topArtist")
        appendLine("Brano #1: $topSong")
        appendLine("Genere #1: $topGenre • Varietà: ${stats.diversityScore}/100")
    }

    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, summary)
    }
    context.startActivity(Intent.createChooser(intent, "Condividi il tuo Wrapped"))
}
