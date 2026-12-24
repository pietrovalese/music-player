package com.pietro.musicplayer.data.converter

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import com.pietro.musicplayer.data.db.SongDao
import com.pietro.musicplayer.data.db.SongEntity
import com.pietro.musicplayer.data.mapper.toDomain
import com.pietro.musicplayer.domain.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class ConvertibleSongItem(
    val song: Song,
    val sizeBytes: Long,
    val mimeType: String,
    val displayName: String,
    val relativePath: String?,
    val isAlreadyOpus: Boolean
) {
    val formatLabel: String
        get() = when {
            isAlreadyOpus -> "OPUS"
            mimeType.contains("mpeg", ignoreCase = true) || displayName.endsWith(".mp3", true) -> "MP3"
            mimeType.contains("flac", ignoreCase = true) || displayName.endsWith(".flac", true) -> "FLAC"
            mimeType.contains("wav", ignoreCase = true) || displayName.endsWith(".wav", true) -> "WAV"
            mimeType.contains("mp4", ignoreCase = true) || displayName.endsWith(".m4a", true) -> "M4A"
            mimeType.contains("aac", ignoreCase = true) -> "AAC"
            else -> displayName.substringAfterLast('.', "AUDIO").uppercase()
        }
}

@Immutable
data class SingleTrackTestResult(
    val originalItem: ConvertibleSongItem,
    val tempOpusFile: File,
    val opusSizeBytes: Long,
    val bitrateKbps: Int,
    val elapsedMs: Long = 0L
)

@Immutable
data class BatchConversionProgress(
    val processed: Int,
    val total: Int,
    val currentTitle: String,
    val savedBytes: Long,
    val failedCount: Int,
    val isRunning: Boolean,
    val elapsedMs: Long = 0L,
    val activeWorkers: Int = 1
)

@Immutable
data class PendingOriginalDelete(
    val songId: Long,
    val uri: Uri,
    val savedBytes: Long
)

@Immutable
data class SpaceOptimizerUiState(
    val isSupportedOnDevice: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
    val isScanning: Boolean = false,
    val isTestingTrack: Boolean = false,
    val testProgress: Float = 0f,
    val totalLibraryBytes: Long = 0L,
    val convertibleSongs: List<ConvertibleSongItem> = emptyList(),
    val alreadyOpusCount: Int = 0,
    val selectedPreset: OpusQualityPreset = OpusQualityPreset.HIGH_FIDELITY,
    val testResult: SingleTrackTestResult? = null,
    val batchProgress: BatchConversionProgress? = null,
    val pendingDeleteOriginals: List<PendingOriginalDelete> = emptyList(),
    val statusMessage: String? = null
)

@Singleton
class SpaceOptimizerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songDao: SongDao,
    private val transcoder: OpusAudioTranscoder
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var conversionJob: Job? = null
    private var testJob: Job? = null

    private val _uiState = MutableStateFlow(SpaceOptimizerUiState())
    val uiState: StateFlow<SpaceOptimizerUiState> = _uiState.asStateFlow()

    fun setQualityPreset(preset: OpusQualityPreset) {
        _uiState.update { it.copy(selectedPreset = preset, statusMessage = null) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    suspend fun refreshAnalysis() = withContext(Dispatchers.IO) {
        _uiState.update { it.copy(isScanning = true, statusMessage = null) }
        try {
            val roomSongs = songDao.getAllSongsOnce().associateBy { it.id }
            val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val projection = buildList {
                add(MediaStore.Audio.Media._ID)
                add(MediaStore.Audio.Media.SIZE)
                add(MediaStore.Audio.Media.MIME_TYPE)
                add(MediaStore.Audio.Media.DISPLAY_NAME)
                if (hasRelativePath) add(MediaStore.Audio.Media.RELATIVE_PATH)
            }.toTypedArray()

            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.SIZE} > 0"
            var totalBytes = 0L
            var opusCount = 0
            val convertible = mutableListOf<ConvertibleSongItem>()

            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val relPathCol = if (hasRelativePath) cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val entity = roomSongs[id] ?: continue
                    val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    val mime = cursor.getString(mimeCol).orEmpty()
                    val displayName = cursor.getString(nameCol).orEmpty()
                    val relPath = if (relPathCol >= 0) cursor.getString(relPathCol) else null
                    val alreadyOpus = mime.contains("opus", ignoreCase = true) ||
                        displayName.endsWith(".opus", ignoreCase = true) ||
                        (mime.contains("ogg", ignoreCase = true) && relPath?.contains("SpotifyOpus") == true)

                    totalBytes += size
                    if (alreadyOpus) {
                        opusCount++
                    } else {
                        convertible.add(
                            ConvertibleSongItem(
                                song = entity.toDomain(),
                                sizeBytes = size,
                                mimeType = mime,
                                displayName = displayName,
                                relativePath = relPath,
                                isAlreadyOpus = false
                            )
                        )
                    }
                }
            }

            convertible.sortByDescending { it.sizeBytes }
            _uiState.update {
                it.copy(
                    isScanning = false,
                    totalLibraryBytes = totalBytes,
                    convertibleSongs = convertible,
                    alreadyOpusCount = opusCount
                )
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isScanning = false,
                    statusMessage = "Errore durante l'analisi: ${e.message ?: "sconosciuto"}"
                )
            }
        }
    }

    fun testSingleTrack(item: ConvertibleSongItem, preset: OpusQualityPreset = _uiState.value.selectedPreset) {
        if (!transcoder.isSupported()) {
            _uiState.update { it.copy(statusMessage = "La conversione nativa in Opus richiede Android 10 o superiore.") }
            return
        }
        testJob?.cancel()
        discardTestTrack()
        testJob = scope.launch {
            _uiState.update { it.copy(isTestingTrack = true, testProgress = 0f, statusMessage = null) }
            val testDir = File(context.cacheDir, "opus_test").apply { mkdirs() }
            val tempFile = File(testDir, "test_${item.song.id}_${preset.bitrateKbps}.ogg")
            val tags = OpusTagMetadata(
                title = item.song.title,
                artist = item.song.artist,
                album = item.song.album,
                genre = item.song.genre,
                year = item.song.year,
                trackNumber = item.song.trackNumber
            )
            try {
                val startMs = SystemClock.elapsedRealtime()
                val result = transcoder.transcodeToOpus(
                    sourceUri = item.song.uri,
                    outputFile = tempFile,
                    preset = preset,
                    tags = tags,
                    onProgress = { progress ->
                        _uiState.update { state -> state.copy(testProgress = progress) }
                    }
                )
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                result.fold(
                    onSuccess = { outFile ->
                        _uiState.update {
                            it.copy(
                                isTestingTrack = false,
                                testProgress = 1f,
                                testResult = SingleTrackTestResult(
                                    originalItem = item,
                                    tempOpusFile = outFile,
                                    opusSizeBytes = outFile.length(),
                                    bitrateKbps = preset.bitrateKbps,
                                    elapsedMs = elapsedMs
                                ),
                                statusMessage = "Test pronto in ${formatElapsedLabel(elapsedMs)}! Confronta la qualità di Opus con l'originale."
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                isTestingTrack = false,
                                testProgress = 0f,
                                statusMessage = "Test fallito: ${err.message ?: "codec non disponibile"}"
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                if (tempFile.exists()) tempFile.delete()
                _uiState.update {
                    it.copy(
                        isTestingTrack = false,
                        testProgress = 0f,
                        statusMessage = "Test annullato."
                    )
                }
            }
        }
    }

    fun cancelTestTrack() {
        testJob?.cancel()
        testJob = null
    }

    fun discardTestTrack() {
        val prev = _uiState.value.testResult
        if (prev != null && prev.tempOpusFile.exists()) {
            prev.tempOpusFile.delete()
        }
        _uiState.update { it.copy(testResult = null) }
    }

    fun confirmTestTrackReplacement() {
        val test = _uiState.value.testResult ?: return
        scope.launch {
            val saved = publishAndReplaceSong(test.originalItem, test.tempOpusFile)
            if (test.tempOpusFile.exists()) test.tempOpusFile.delete()
            if (saved != null) {
                _uiState.update { state ->
                    state.copy(
                        testResult = null,
                        pendingDeleteOriginals = (state.pendingDeleteOriginals + saved).distinctBy { it.songId },
                        convertibleSongs = state.convertibleSongs.filterNot { it.song.id == test.originalItem.song.id },
                        alreadyOpusCount = state.alreadyOpusCount + 1,
                        statusMessage = "Brano convertito! Conferma l'eliminazione dell'originale per liberare spazio."
                    )
                }
            } else {
                _uiState.update {
                    it.copy(statusMessage = "Impossibile salvare il brano convertito in libreria.")
                }
            }
        }
    }

    fun startBatchConversion(
        items: List<ConvertibleSongItem>,
        preset: OpusQualityPreset = _uiState.value.selectedPreset
    ) {
        if (items.isEmpty() || conversionJob?.isActive == true) return
        if (!transcoder.isSupported()) {
            _uiState.update { it.copy(statusMessage = "La conversione nativa in Opus richiede Android 10 o superiore.") }
            return
        }

        conversionJob = scope.launch {
            val workDir = File(context.cacheDir, "opus_batch").apply { mkdirs() }
            val workerCount = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 3)
            val semaphore = Semaphore(workerCount)
            val dbMutex = Mutex()
            val fallbackMutex = Mutex()
            val processed = AtomicInteger(0)
            val failedCount = AtomicInteger(0)
            val savedBytes = AtomicLong(0L)
            val pendingDeletes = Collections.synchronizedList(mutableListOf<PendingOriginalDelete>())
            val convertedIds = Collections.synchronizedSet(mutableSetOf<Long>())
            val startMs = SystemClock.elapsedRealtime()

            _uiState.update {
                it.copy(
                    batchProgress = BatchConversionProgress(
                        processed = 0,
                        total = items.size,
                        currentTitle = items.first().song.title,
                        savedBytes = 0L,
                        failedCount = 0,
                        isRunning = true,
                        elapsedMs = 0L,
                        activeWorkers = workerCount
                    ),
                    statusMessage = null
                )
            }

            try {
                coroutineScope {
                    items.map { item ->
                        async(Dispatchers.Default) {
                            semaphore.withPermit {
                                val tempFile = File(workDir, "conv_${item.song.id}.ogg")
                                val tags = OpusTagMetadata(
                                    title = item.song.title,
                                    artist = item.song.artist,
                                    album = item.song.album,
                                    genre = item.song.genre,
                                    year = item.song.year,
                                    trackNumber = item.song.trackNumber
                                )
                                var res = transcoder.transcodeToOpus(item.song.uri, tempFile, preset, tags)
                                if (res.isFailure) {
                                    // Sequential 1-time retry for OEMs capping simultaneous MediaCodec instances
                                    res = fallbackMutex.withLock {
                                        if (tempFile.exists()) tempFile.delete()
                                        transcoder.transcodeToOpus(item.song.uri, tempFile, preset, tags)
                                    }
                                }
                                if (res.isSuccess) {
                                    val pendingDelete = dbMutex.withLock {
                                        publishAndReplaceSong(item, tempFile)
                                    }
                                    if (pendingDelete != null) {
                                        savedBytes.addAndGet(pendingDelete.savedBytes)
                                        pendingDeletes.add(pendingDelete)
                                        convertedIds.add(item.song.id)
                                    } else {
                                        failedCount.incrementAndGet()
                                    }
                                } else {
                                    failedCount.incrementAndGet()
                                }
                                if (tempFile.exists()) tempFile.delete()
                                val done = processed.incrementAndGet()
                                val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)

                                _uiState.update { state ->
                                    state.copy(
                                        batchProgress = BatchConversionProgress(
                                            processed = done,
                                            total = items.size,
                                            currentTitle = item.song.title,
                                            savedBytes = savedBytes.get(),
                                            failedCount = failedCount.get(),
                                            isRunning = true,
                                            elapsedMs = elapsed,
                                            activeWorkers = workerCount
                                        )
                                    )
                                }
                            }
                        }
                    }.awaitAll()
                }

                val finalElapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                val finalDeletes = synchronized(pendingDeletes) { pendingDeletes.toList() }
                val finalConverted = synchronized(convertedIds) { convertedIds.toSet() }
                val finalFailed = failedCount.get()
                val finalSaved = savedBytes.get()
                val finalProcessed = processed.get()

                _uiState.update { state ->
                    val mergedPending = (state.pendingDeleteOriginals + finalDeletes).distinctBy { it.songId }
                    state.copy(
                        batchProgress = BatchConversionProgress(
                            processed = finalProcessed,
                            total = items.size,
                            currentTitle = "",
                            savedBytes = finalSaved,
                            failedCount = finalFailed,
                            isRunning = false,
                            elapsedMs = finalElapsed,
                            activeWorkers = workerCount
                        ),
                        pendingDeleteOriginals = mergedPending,
                        convertibleSongs = state.convertibleSongs.filterNot { it.song.id in finalConverted },
                        alreadyOpusCount = state.alreadyOpusCount + finalConverted.size,
                        statusMessage = "Conversione completata in ${formatElapsedLabel(finalElapsed)}: ${finalConverted.size} brani convertiti" +
                            (if (finalFailed > 0) " ($finalFailed errori)" else "") +
                            ". Elimina gli originali per liberare spazio."
                    )
                }
            } catch (_: CancellationException) {
                val finalDeletes = synchronized(pendingDeletes) { pendingDeletes.toList() }
                val finalConverted = synchronized(convertedIds) { convertedIds.toSet() }
                _uiState.update { state ->
                    val mergedPending = (state.pendingDeleteOriginals + finalDeletes).distinctBy { it.songId }
                    state.copy(
                        batchProgress = null,
                        pendingDeleteOriginals = mergedPending,
                        convertibleSongs = state.convertibleSongs.filterNot { it.song.id in finalConverted },
                        alreadyOpusCount = state.alreadyOpusCount + finalConverted.size,
                        statusMessage = "Conversione annullata (${finalConverted.size} brani già convertiti)."
                    )
                }
            } finally {
                workDir.deleteRecursively()
            }
        }
    }

    fun cancelBatchConversion() {
        conversionJob?.cancel()
    }

    fun completeOriginalsDeletion(songIds: List<Long>) {
        if (songIds.isEmpty()) return
        scope.launch {
            songIds.chunked(500).forEach { chunk ->
                songDao.deleteSongsByIds(chunk)
            }
            val deletedSet = songIds.toSet()
            _uiState.update { state ->
                state.copy(
                    pendingDeleteOriginals = state.pendingDeleteOriginals.filterNot { it.songId in deletedSet },
                    statusMessage = "Originali rimossi: spazio liberato con successo!"
                )
            }
            refreshAnalysis()
        }
    }

    private suspend fun publishAndReplaceSong(
        item: ConvertibleSongItem,
        opusFile: File
    ): PendingOriginalDelete? = withContext(Dispatchers.IO) {
        if (!opusFile.exists() || opusFile.length() <= 0L) return@withContext null
        val oldEntity = songDao.getSongByIdOnce(item.song.id) ?: return@withContext null

        val preservedArtUri = preserveLocalArtworkIfNeeded(oldEntity)
        val baseName = sanitizeFileName(
            item.displayName.substringBeforeLast('.', item.song.title).ifBlank { item.song.title }
        )
        val targetFileName = "$baseName.ogg"
        val targetRelPath = "Music/SpotifyOpus/"

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, targetFileName)
            put(MediaStore.Audio.Media.TITLE, oldEntity.title)
            put(MediaStore.Audio.Media.ARTIST, oldEntity.artist)
            put(MediaStore.Audio.Media.ALBUM, oldEntity.album)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/ogg")
            put(MediaStore.Audio.Media.DURATION, oldEntity.duration)
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            if (oldEntity.year != null && oldEntity.year > 0) {
                put(MediaStore.Audio.Media.YEAR, oldEntity.year)
            }
            if (oldEntity.trackNumber != null && oldEntity.trackNumber > 0) {
                put(MediaStore.Audio.Media.TRACK, oldEntity.trackNumber)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, targetRelPath)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val newUri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext null

        try {
            resolver.openOutputStream(newUri)?.use { out ->
                BufferedInputStream(FileInputStream(opusFile), IO_BUFFER_BYTES).use { input ->
                    input.copyTo(out, IO_BUFFER_BYTES)
                }
            } ?: run {
                resolver.delete(newUri, null, null)
                return@withContext null
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val readyValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                resolver.update(newUri, readyValues, null, null)
            }

            val newSongId = ContentUris.parseId(newUri)
            val replacement = oldEntity.copy(
                id = newSongId,
                uri = newUri.toString(),
                remoteArtworkUrl = oldEntity.remoteArtworkUrl ?: preservedArtUri
            )
            songDao.replaceSongPreservingRelations(oldEntity.id, replacement)

            val saved = (item.sizeBytes - opusFile.length()).coerceAtLeast(0L)
            PendingOriginalDelete(
                songId = oldEntity.id,
                uri = item.song.uri,
                savedBytes = saved
            )
        } catch (_: Exception) {
            runCatching { resolver.delete(newUri, null, null) }
            null
        }
    }

    private fun preserveLocalArtworkIfNeeded(entity: SongEntity): String? {
        if (!entity.remoteArtworkUrl.isNullOrBlank() || entity.albumId <= 0L) return null
        return try {
            val artDir = File(context.filesDir, "converted_art").apply { mkdirs() }
            val outFile = File(artDir, "${entity.id}.jpg")
            if (outFile.exists() && outFile.length() > 0L) {
                return Uri.fromFile(outFile).toString()
            }
            val artUri = ContentUris.withAppendedId(ALBUM_ART_CONTENT_URI, entity.albumId)
            val copied = context.contentResolver.openInputStream(artUri)?.use { input ->
                FileOutputStream(outFile).use { out ->
                    input.copyTo(out) > 0L
                }
            } ?: false
            if (copied) Uri.fromFile(outFile).toString() else null
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]+"), "_").trim().ifBlank { "track" }

    private fun formatElapsedLabel(elapsedMs: Long): String {
        val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1000.0
        return if (totalSeconds >= 60.0) {
            val mins = (totalSeconds / 60.0).toInt()
            val secs = (totalSeconds % 60.0).toInt()
            "${mins}m ${secs}s"
        } else {
            String.format(Locale.getDefault(), "%.1f s", totalSeconds)
        }
    }

    private companion object {
        const val IO_BUFFER_BYTES = 64 * 1024
        val ALBUM_ART_CONTENT_URI: Uri = Uri.parse("content://media/external/audio/albumart")
    }
}
