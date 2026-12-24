package com.pietro.musicplayer.ui.profile

import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.pietro.musicplayer.data.converter.ConvertibleSongItem
import com.pietro.musicplayer.data.converter.OpusQualityPreset
import com.pietro.musicplayer.data.converter.PendingOriginalDelete
import com.pietro.musicplayer.ui.library.LibraryViewModel
import com.pietro.musicplayer.ui.theme.*
import java.util.Locale

@Composable
fun SpaceOptimizerScreen(
    viewModel: LibraryViewModel,
    isActive: Boolean = true,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.spaceOptimizerState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var pendingDeleteBatchIds by remember { mutableStateOf<List<Long>>(emptyList()) }

    BackHandler(enabled = isActive, onBack = onDismiss)

    LaunchedEffect(Unit) {
        viewModel.refreshSpaceAnalysis()
    }

    val deleteRequestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingDeleteBatchIds.isNotEmpty()) {
            viewModel.completeOpusOriginalsDeletion(pendingDeleteBatchIds)
        }
        pendingDeleteBatchIds = emptyList()
    }

    fun requestDeleteOriginals(items: List<PendingOriginalDelete>) {
        if (items.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val uris = items.map { it.uri }
            pendingDeleteBatchIds = items.map { it.songId }
            val sender = MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender
            deleteRequestLauncher.launch(IntentSenderRequest.Builder(sender).build())
        } else {
            val deletedIds = mutableListOf<Long>()
            for (item in items) {
                val removed = runCatching {
                    context.contentResolver.delete(item.uri, null, null) > 0
                }.getOrDefault(false)
                if (removed) deletedIds.add(item.songId)
            }
            if (deletedIds.isNotEmpty()) {
                viewModel.completeOpusOriginalsDeletion(deletedIds)
            }
        }
    }

    val filteredSongs = remember(state.convertibleSongs, searchQuery) {
        if (searchQuery.isBlank()) state.convertibleSongs
        else state.convertibleSongs.filter {
            it.song.title.contains(searchQuery, ignoreCase = true) ||
                it.song.artist.contains(searchQuery, ignoreCase = true) ||
                it.formatLabel.contains(searchQuery, ignoreCase = true)
        }
    }

    val convertibleBytes = remember(state.convertibleSongs) {
        state.convertibleSongs.sumOf { it.sizeBytes }
    }
    val estimatedSavedBytes = (convertibleBytes * (1f - state.selectedPreset.estimatedRatio)).toLong()
        .coerceAtLeast(0L)
    val selectedItems = remember(state.convertibleSongs, selectedIds) {
        state.convertibleSongs.filter { it.song.id in selectedIds }
    }
    val isBatchRunning = state.batchProgress?.isRunning == true

    val touchBlocker = if (isActive) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = {}
        )
    } else Modifier

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(touchBlocker)
            .background(SpotifyBlack)
            .systemBarsPadding()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            // ─── Header ───────────────────────────────────────────────────────
            item(key = "opt_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFF1A3A2A), SpotifyBlack)
                            )
                        )
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            tint = SpotifyWhite
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Ottimizza spazio (Opus)",
                            style = MaterialTheme.typography.titleLarge,
                            color = SpotifyWhite,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Conversione locale ad alta fedeltà (48 kHz)",
                            style = MaterialTheme.typography.bodySmall,
                            color = SpotifyLightGrey
                        )
                    }
                    IconButton(
                        onClick = { viewModel.refreshSpaceAnalysis() },
                        enabled = !state.isScanning && !isBatchRunning
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Rianalizza libreria",
                            tint = SpotifyWhite
                        )
                    }
                }
            }

            if (!state.isSupportedOnDevice) {
                item(key = "opt_unsupported") {
                    Surface(
                        color = Color(0xFF3A1A1A),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(
                            "La conversione nativa in Opus richiede Android 10 (API 29) o superiore.",
                            color = SpotifyWhite,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }

            // ─── Card Riepilogo Spazio ────────────────────────────────────────
            item(key = "opt_summary") {
                Surface(
                    color = SpotifyDarkGrey,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Storage,
                                contentDescription = null,
                                tint = SpotifyGreen,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Spazio libreria: ${formatBytes(state.totalLibraryBytes)}",
                                style = MaterialTheme.typography.titleMedium,
                                color = SpotifyWhite
                            )
                        }
                        if (state.isScanning) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = SpotifyGreen,
                                trackColor = SpotifyMedGrey
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SummaryMiniBox(
                                    value = "${state.convertibleSongs.size}",
                                    label = "Convertibili",
                                    accent = SpotifyWhite,
                                    modifier = Modifier.weight(1f)
                                )
                                SummaryMiniBox(
                                    value = "${state.alreadyOpusCount}",
                                    label = "Già in Opus",
                                    accent = SpotifyGreen,
                                    modifier = Modifier.weight(1f)
                                )
                                SummaryMiniBox(
                                    value = "~${formatBytes(estimatedSavedBytes)}",
                                    label = "Risparmio stimato",
                                    accent = Color(0xFF00E5FF),
                                    modifier = Modifier.weight(1.2f)
                                )
                            }
                        }
                    }
                }
            }

            // ─── Selettore Qualità Opus ───────────────────────────────────────
            item(key = "opt_presets") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Qualità audio Opus",
                        style = MaterialTheme.typography.titleSmall,
                        color = SpotifyWhite
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OpusQualityPreset.entries.forEach { preset ->
                            val selected = state.selectedPreset == preset
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) SpotifyGreen.copy(alpha = 0.2f) else SpotifyDarkGrey,
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) SpotifyGreen else SpotifySubtleGrey.copy(alpha = 0.4f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !isBatchRunning) {
                                        viewModel.setOpusQualityPreset(preset)
                                    }
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        preset.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (selected) SpotifyGreen else SpotifyWhite,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        when (preset) {
                                            OpusQualityPreset.BALANCED -> "Bilanciato"
                                            OpusQualityPreset.HIGH_FIDELITY -> "Consigliato"
                                            OpusQualityPreset.MAXIMUM -> "Max fedeltà"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SpotifyLightGrey,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        state.selectedPreset.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = SpotifyLightGrey
                    )
                }
            }

            // ─── Indicatore Test in corso / Card Confronto A/B ────────────────
            if (state.isTestingTrack) {
                item(key = "opt_testing_loader") {
                    val pct = (state.testProgress * 100f).toInt().coerceIn(0, 100)
                    Surface(
                        color = SpotifyMedGrey,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Conversione di prova (${state.selectedPreset.label}) • $pct%",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = SpotifyWhite,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { viewModel.cancelOpusTest() }) {
                                    Text("Annulla", color = Color(0xFFFF8A80))
                                }
                            }
                            LinearProgressIndicator(
                                progress = { state.testProgress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = SpotifyGreen,
                                trackColor = SpotifyDarkGrey
                            )
                        }
                    }
                }
            }

            state.testResult?.let { test ->
                item(key = "opt_test_card") {
                    val savedPct = if (test.originalItem.sizeBytes > 0L) {
                        (((test.originalItem.sizeBytes - test.opusSizeBytes).toFloat() /
                            test.originalItem.sizeBytes.toFloat()) * 100f).toInt().coerceAtLeast(0)
                    } else 0

                    Surface(
                        color = SpotifyDarkGrey,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.5.dp, SpotifyGreen),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    tint = SpotifyGreen,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (test.elapsedMs > 0L) {
                                        "Confronto A/B pronto • ${formatElapsed(test.elapsedMs)}"
                                    } else {
                                        "Confronto A/B pronto"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = SpotifyGreen
                                )
                            }
                            Text(
                                "${test.originalItem.song.title} • ${test.originalItem.song.artist}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SpotifyWhite,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${test.originalItem.formatLabel}: ${formatBytes(test.originalItem.sizeBytes)} → Opus (${test.bitrateKbps}k): ${formatBytes(test.opusSizeBytes)} (-$savedPct%)",
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.playOpusTestFile(test) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                                    shape = RoundedCornerShape(20.dp)
                                ) {
                                    Icon(Icons.Default.PlayArrow, null, tint = SpotifyBlack, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Opus", color = SpotifyBlack, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = { viewModel.playOriginalForComparison(test.originalItem) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(20.dp),
                                    border = BorderStroke(1.dp, SpotifyWhite.copy(alpha = 0.5f))
                                ) {
                                    Icon(Icons.Default.PlayArrow, null, tint = SpotifyWhite, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Originale", color = SpotifyWhite)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.confirmOpusTestReplacement() },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0D73EC)),
                                    shape = RoundedCornerShape(20.dp)
                                ) {
                                    Text("Tieni Opus", color = SpotifyWhite, fontWeight = FontWeight.Bold)
                                }
                                TextButton(
                                    onClick = { viewModel.discardOpusTest() },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Scarta test", color = SpotifyLightGrey)
                                }
                            }
                        }
                    }
                }
            }

            // ─── Banner Avanzamento Batch ─────────────────────────────────────
            state.batchProgress?.let { progress ->
                item(key = "opt_batch_progress") {
                    val frac = if (progress.total > 0) progress.processed.toFloat() / progress.total.toFloat() else 0f
                    Surface(
                        color = SpotifyMedGrey,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (progress.isRunning) {
                                        val workersSuffix = if (progress.activeWorkers > 1) " (${progress.activeWorkers}× parallelo)" else ""
                                        "Conversione ${progress.processed}/${progress.total}$workersSuffix"
                                    } else {
                                        "Completato (${progress.processed}/${progress.total})"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = SpotifyWhite
                                )
                                if (progress.isRunning) {
                                    TextButton(onClick = { viewModel.cancelOpusConversion() }) {
                                        Text("Annulla", color = Color(0xFFFF8A80))
                                    }
                                }
                            }
                            LinearProgressIndicator(
                                progress = { frac.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = SpotifyGreen,
                                trackColor = SpotifyDarkGrey
                            )
                            Text(
                                if (progress.isRunning) {
                                    val timing = if (progress.processed > 0 && progress.elapsedMs > 0L) {
                                        val remaining = (progress.total - progress.processed).coerceAtLeast(0)
                                        val etaMs = ((progress.elapsedMs.toDouble() / progress.processed.toDouble()) * remaining).toLong()
                                        " • ${formatElapsed(progress.elapsedMs)} • ETA ~${formatElapsed(etaMs)}"
                                    } else ""
                                    "${progress.currentTitle}$timing"
                                } else {
                                    val elapsedSuffix = if (progress.elapsedMs > 0L) " in ${formatElapsed(progress.elapsedMs)}" else ""
                                    "Spazio recuperabile: ${formatBytes(progress.savedBytes)}$elapsedSuffix" +
                                        if (progress.failedCount > 0) " • Errori: ${progress.failedCount}" else ""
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

            // ─── Banner Conferma Eliminazione Originali ───────────────────────
            if (state.pendingDeleteOriginals.isNotEmpty()) {
                val totalSaved = state.pendingDeleteOriginals.sumOf { it.savedBytes }
                item(key = "opt_delete_banner") {
                    Surface(
                        color = Color(0xFF143524),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, SpotifyGreen),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "${state.pendingDeleteOriginals.size} originali pronti per la rimozione",
                                style = MaterialTheme.typography.titleSmall,
                                color = SpotifyGreen
                            )
                            Text(
                                "Playlist, preferiti, metadati e Wrapped sono già stati migrati sui nuovi file Opus.",
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyWhite
                            )
                            Button(
                                onClick = { requestDeleteOriginals(state.pendingDeleteOriginals) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                                shape = RoundedCornerShape(20.dp)
                            ) {
                                Icon(Icons.Default.DeleteOutline, null, tint = SpotifyBlack)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Libera ${formatBytes(totalSaved)} (elimina originali)",
                                    color = SpotifyBlack,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // ─── Messaggio di stato ───────────────────────────────────────────
            state.statusMessage?.let { msg ->
                item(key = "opt_status_msg") {
                    Surface(
                        color = SpotifyDarkGrey,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = SpotifyGreen,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyWhite,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // ─── Pulsanti Azione Batch ────────────────────────────────────────
            if (state.convertibleSongs.isNotEmpty() && state.isSupportedOnDevice) {
                item(key = "opt_batch_buttons") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.startBatchOpusConversion(state.convertibleSongs) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isBatchRunning && !state.isTestingTrack,
                            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Text(
                                "Converti tutta la libreria (${state.convertibleSongs.size} brani)",
                                color = SpotifyBlack,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (selectedItems.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.startBatchOpusConversion(selectedItems)
                                    selectedIds = emptySet()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !isBatchRunning && !state.isTestingTrack,
                                shape = RoundedCornerShape(24.dp),
                                border = BorderStroke(1.dp, SpotifyGreen)
                            ) {
                                Text(
                                    "Converti selezionati (${selectedItems.size})",
                                    color = SpotifyGreen,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // ─── Barra di ricerca brani ───────────────────────────────────────
            if (state.convertibleSongs.isNotEmpty()) {
                item(key = "opt_search") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Text(
                            "Testa un singolo brano o seleziona",
                            style = MaterialTheme.typography.titleSmall,
                            color = SpotifyWhite
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Cerca un brano da testare...", color = SpotifyLightGrey) },
                            leadingIcon = { Icon(Icons.Default.Search, null, tint = SpotifyLightGrey) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Default.Clear, contentDescription = "Pulisci", tint = SpotifyLightGrey)
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = SpotifyGreen,
                                unfocusedBorderColor = SpotifySubtleGrey,
                                focusedTextColor = SpotifyWhite,
                                unfocusedTextColor = SpotifyWhite,
                                cursorColor = SpotifyGreen
                            )
                        )
                    }
                }

                items(
                    items = filteredSongs,
                    key = { it.song.id },
                    contentType = { "convertible_song_row" }
                ) { item ->
                    val estOpusBytes = (item.sizeBytes * state.selectedPreset.estimatedRatio).toLong()
                    val checked = item.song.id in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isBatchRunning) {
                                selectedIds = if (checked) selectedIds - item.song.id else selectedIds + item.song.id
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                selectedIds = if (isChecked) selectedIds + item.song.id else selectedIds - item.song.id
                            },
                            colors = CheckboxDefaults.colors(
                                checkedColor = SpotifyGreen,
                                checkmarkColor = SpotifyBlack,
                                uncheckedColor = SpotifyLightGrey
                            )
                        )
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(SpotifyMedGrey),
                            contentAlignment = Alignment.Center
                        ) {
                            if (item.song.albumArtUri != null) {
                                AsyncImage(
                                    model = item.song.albumArtUri,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Default.MusicNote, null, tint = SpotifyLightGrey, modifier = Modifier.size(20.dp))
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.song.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = SpotifyWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${item.song.artist} • ${item.formatLabel} ${formatBytes(item.sizeBytes)} → ~${formatBytes(estOpusBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = SpotifyLightGrey,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        TextButton(
                            onClick = { viewModel.testSingleOpusConversion(item) },
                            enabled = state.isSupportedOnDevice && !state.isTestingTrack && !isBatchRunning
                        ) {
                            Text(
                                "Testa",
                                color = SpotifyGreen,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            } else if (!state.isScanning) {
                item(key = "opt_empty") {
                    Text(
                        "Tutti i brani rilevati sono già ottimizzati in Opus!",
                        color = SpotifyGreen,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryMiniBox(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = SpotifyMedGrey,
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.titleSmall,
                color = accent,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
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

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.getDefault(), "%.1f MB", mb)
    }
}

private fun formatElapsed(elapsedMs: Long): String {
    val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1000.0
    return if (totalSeconds >= 60.0) {
        val mins = (totalSeconds / 60.0).toInt()
        val secs = (totalSeconds % 60.0).toInt()
        "${mins}m ${secs}s"
    } else {
        String.format(Locale.getDefault(), "%.1f s", totalSeconds)
    }
}
