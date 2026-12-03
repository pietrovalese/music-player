package com.pietro.musicplayer.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "songs")
data class SongEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val duration: Long,
    val uri: String,
    val genre: String?,
    val year: Int?,
    val trackNumber: Int?,
    val isFavorite: Boolean = false,
    val dateAdded: Long = System.currentTimeMillis(),
    val rawTitle: String? = null,
    val rawArtist: String? = null,
    val remoteArtworkUrl: String? = null,
    val metadataStatus: Int = METADATA_PENDING,
    val metadataSource: String? = null,
    val metadataUpdatedAt: Long = 0L
) {
    companion object {
        const val METADATA_PENDING = 0
        const val METADATA_LOCAL_ONLY = 1
        const val METADATA_ENRICHED = 2
        const val METADATA_RETRY = 3
    }
}
