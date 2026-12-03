package com.pietro.musicplayer.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SongDao {
    @Query("SELECT * FROM songs ORDER BY title ASC")
    fun getAllSongs(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs")
    suspend fun getAllSongsOnce(): List<SongEntity>

    @Query("SELECT id FROM songs")
    suspend fun getAllSongIds(): List<Long>

    @Query("SELECT id FROM songs WHERE isFavorite = 1")
    suspend fun getFavoriteSongIds(): List<Long>

    @Query("SELECT * FROM songs WHERE title LIKE '%' || :query || '%' OR artist LIKE '%' || :query || '%' OR album LIKE '%' || :query || '%' ORDER BY title ASC")
    fun searchSongs(query: String): Flow<List<SongEntity>>

    @Upsert
    suspend fun upsertSongs(songs: List<SongEntity>)

    @Query("DELETE FROM songs WHERE id IN (:ids)")
    suspend fun deleteSongsByIds(ids: List<Long>)

    @Query("UPDATE songs SET isFavorite = :isFavorite WHERE id = :songId")
    suspend fun setFavorite(songId: Long, isFavorite: Boolean)

    @Query("SELECT * FROM songs WHERE metadataStatus IN (0, 3) ORDER BY dateAdded DESC")
    suspend fun getSongsNeedingMetadataEnrichment(): List<SongEntity>

    @Query(
        """
        UPDATE songs
        SET title = :title,
            artist = :artist,
            album = :album,
            genre = :genre,
            year = :year,
            remoteArtworkUrl = :remoteArtworkUrl,
            metadataStatus = :status,
            metadataSource = :source,
            metadataUpdatedAt = :updatedAt
        WHERE id = :songId
        """
    )
    suspend fun updateEnrichedMetadata(
        songId: Long,
        title: String,
        artist: String,
        album: String,
        genre: String?,
        year: Int?,
        remoteArtworkUrl: String?,
        status: Int,
        source: String?,
        updatedAt: Long
    )
}
