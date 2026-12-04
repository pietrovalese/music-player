package com.pietro.musicplayer.data.metadata

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.pietro.musicplayer.data.db.SongDao
import com.pietro.musicplayer.data.db.SongEntity
import com.pietro.musicplayer.domain.metadata.LocalMetadataCleaner
import com.pietro.musicplayer.domain.metadata.MetadataMatchScorer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
sealed interface MetadataSyncState {
    data object Idle : MetadataSyncState
    data class Enriching(
        val processed: Int,
        val total: Int,
        val updatedCount: Int
    ) : MetadataSyncState
    data class Completed(
        val checkedCount: Int,
        val updatedCount: Int
    ) : MetadataSyncState
}

/**
 * Coordinates background metadata enrichment for newly added or imperfectly tagged songs using
 * local cleaning rules plus public music databases (iTunes & MusicBrainz).
 */
@Singleton
class MetadataEnricher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songDao: SongDao,
    private val client: PublicMusicMetadataClient
) {
    private val mutex = Mutex()

    private val _state = MutableStateFlow<MetadataSyncState>(MetadataSyncState.Idle)
    val state: StateFlow<MetadataSyncState> = _state.asStateFlow()

    suspend fun enrichPendingSongs(maxPerRun: Int = DEFAULT_BATCH_SIZE) = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) return@withContext

        try {
            val pending = songDao.getSongsNeedingMetadataEnrichment()
            if (pending.isEmpty()) {
                _state.value = MetadataSyncState.Completed(checkedCount = 0, updatedCount = 0)
                delay(2_500L)
                return@withContext
            }

            val now = System.currentTimeMillis()
            val sevenDaysAgo = now - SEVEN_DAYS_MS

            val prioritized = pending
                .map { entity ->
                    val cleaned = LocalMetadataCleaner.clean(
                        title = entity.rawTitle ?: entity.title,
                        artist = entity.rawArtist ?: entity.artist,
                        album = entity.album,
                        genre = entity.genre,
                        year = entity.year
                    )
                    val hasLocalArt = hasReadableLocalArt(entity.albumId)
                    val priority = when {
                        cleaned.needsRemoteLookup || !hasLocalArt -> 0
                        entity.dateAdded >= sevenDaysAgo -> 1
                        else -> 2
                    }
                    Triple(entity, cleaned, priority to hasLocalArt)
                }
                .sortedWith(
                    compareBy<Triple<SongEntity, com.pietro.musicplayer.domain.metadata.CleanedLocalMetadata, Pair<Int, Boolean>>> {
                        it.third.first
                    }.thenByDescending { it.first.dateAdded }
                )
                .take(maxPerRun)

            val total = prioritized.size
            var processed = 0
            var updatedCount = 0
            var consecutiveNetworkErrors = 0

            _state.value = MetadataSyncState.Enriching(processed = 0, total = total, updatedCount = 0)

            for ((entity, cleaned, flags) in prioritized) {
                val hasLocalArt = flags.second
                val outcome = client.lookupBestMatch(cleaned, entity.duration)
                val ts = System.currentTimeMillis()

                when (outcome) {
                    is MetadataLookupOutcome.Matched -> {
                        consecutiveNetworkErrors = 0
                        val merged = MetadataMatchScorer.mergeSafe(
                            local = cleaned,
                            match = outcome.match,
                            hasLocalArtwork = hasLocalArt
                        )
                        songDao.updateEnrichedMetadata(
                            songId = entity.id,
                            title = merged.title,
                            artist = merged.artist,
                            album = merged.album,
                            genre = merged.genre,
                            year = merged.year ?: entity.year,
                            remoteArtworkUrl = merged.remoteArtworkUrl ?: entity.remoteArtworkUrl,
                            status = SongEntity.METADATA_ENRICHED,
                            source = merged.source,
                            updatedAt = ts
                        )
                        updatedCount++
                    }

                    MetadataLookupOutcome.NoMatch -> {
                        consecutiveNetworkErrors = 0
                        songDao.updateEnrichedMetadata(
                            songId = entity.id,
                            title = cleaned.title,
                            artist = cleaned.artist,
                            album = cleaned.album,
                            genre = cleaned.genre,
                            year = cleaned.year ?: entity.year,
                            remoteArtworkUrl = entity.remoteArtworkUrl,
                            status = SongEntity.METADATA_LOCAL_ONLY,
                            source = SOURCE_LOCAL,
                            updatedAt = ts
                        )
                    }

                    is MetadataLookupOutcome.NetworkFailure -> {
                        consecutiveNetworkErrors++
                        songDao.updateEnrichedMetadata(
                            songId = entity.id,
                            title = cleaned.title,
                            artist = cleaned.artist,
                            album = cleaned.album,
                            genre = cleaned.genre,
                            year = cleaned.year ?: entity.year,
                            remoteArtworkUrl = entity.remoteArtworkUrl,
                            status = SongEntity.METADATA_RETRY,
                            source = entity.metadataSource,
                            updatedAt = ts
                        )
                        if (consecutiveNetworkErrors >= MAX_CONSECUTIVE_ERRORS) {
                            break
                        }
                    }
                }

                processed++
                _state.value = MetadataSyncState.Enriching(
                    processed = processed,
                    total = total,
                    updatedCount = updatedCount
                )
            }

            _state.value = MetadataSyncState.Completed(
                checkedCount = processed,
                updatedCount = updatedCount
            )
            delay(3_000L)
        } finally {
            _state.value = MetadataSyncState.Idle
            mutex.unlock()
        }
    }

    private fun hasReadableLocalArt(albumId: Long): Boolean {
        if (albumId <= 0L) return false
        val uri = ContentUris.withAppendedId(ALBUM_ART_CONTENT_URI, albumId)
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                stream.read() != -1
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        const val DEFAULT_BATCH_SIZE = 60
        const val MAX_CONSECUTIVE_ERRORS = 3
        const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
        const val SOURCE_LOCAL = "local"
        val ALBUM_ART_CONTENT_URI: Uri = Uri.parse("content://media/external/audio/albumart")
    }
}
