package com.pietro.musicplayer.ui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pietro.musicplayer.R
import com.pietro.musicplayer.domain.recommendation.StatsPreviewRange
import com.pietro.musicplayer.ui.theme.*
import com.pietro.musicplayer.update.UpdateUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileSettingsSheet(
    totalSongs: Int,
    favoriteSongs: Int,
    currentVersion: String,
    updateState: UpdateUiState,
    onOpenStatsPreview: (StatsPreviewRange) -> Unit,
    onOpenSpaceOptimizer: () -> Unit,
    onOpenUpdates: () -> Unit,
    onDismiss: () -> Unit
) {
    val hasUpdateBadge = updateState is UpdateUiState.UpdateAvailable ||
        updateState is UpdateUiState.ReadyToInstall

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SpotifyDarkGrey,
        dragHandle = { BottomSheetDefaults.DragHandle(color = SpotifySubtleGrey) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ─── Header Profilo ───────────────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF1F3B2D), SpotifyMedGrey)
                        )
                    )
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(id = R.drawable.spotify_logo),
                    contentDescription = "Spotify",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Il tuo profilo",
                        style = MaterialTheme.typography.titleMedium,
                        color = SpotifyWhite,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "$totalSongs brani • $favoriteSongs preferiti • v$currentVersion",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpotifyLightGrey,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // ─── Sezione Statistiche in anteprima ─────────────────────────────
            Surface(
                color = SpotifyMedGrey,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onOpenStatsPreview(StatsPreviewRange.CURRENT_MONTH) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF7358FF).copy(alpha = 0.25f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Insights,
                                contentDescription = null,
                                tint = Color(0xFFB4A4FF),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Statistiche e Wrapped in anteprima",
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyWhite
                            )
                            Text(
                                text = "Consulta i tuoi ascolti in qualsiasi momento",
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = SpotifyLightGrey
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatsPreviewRange.entries.forEach { range ->
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = SpotifyDarkGrey,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { onOpenStatsPreview(range) }
                            ) {
                                Text(
                                    text = range.label,
                                    color = SpotifyWhite,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .padding(horizontal = 8.dp, vertical = 9.dp)
                                        .wrapContentWidth(Alignment.CenterHorizontally)
                                )
                            }
                        }
                    }
                }
            }

            // ─── Sezione Ottimizza Spazio (Opus) ──────────────────────────────
            Surface(
                color = SpotifyMedGrey,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenSpaceOptimizer)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF00E5FF).copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = null,
                            tint = Color(0xFF00E5FF),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ottimizza spazio (Opus)",
                            style = MaterialTheme.typography.titleSmall,
                            color = SpotifyWhite
                        )
                        Text(
                            text = "Testa o converti MP3 in Opus mantenendo qualità e playlist",
                            style = MaterialTheme.typography.bodySmall,
                            color = SpotifyLightGrey
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = SpotifyLightGrey
                    )
                }
            }

            // ─── Sezione Aggiornamenti OTA ────────────────────────────────────
            Surface(
                color = SpotifyMedGrey,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenUpdates)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SpotifyGreen.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = null,
                            tint = SpotifyGreen,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Aggiornamenti OTA",
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyWhite
                            )
                            if (hasUpdateBadge) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    color = SpotifyGreen,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = "Nuova versione",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SpotifyBlack,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = "Versione installata v$currentVersion",
                            style = MaterialTheme.typography.bodySmall,
                            color = SpotifyLightGrey
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = SpotifyLightGrey
                    )
                }
            }
        }
    }
}
