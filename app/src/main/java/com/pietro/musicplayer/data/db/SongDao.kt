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

    @Query("SELECT * FROM songs WHERE id = :songId LIMIT 1")
    suspend fun getSongByIdOnce(songId: Long): SongEntity?

    @Query("SELECT * FROM songs WHERE metadataStatus IN (0, 3) ORDER BY dateAdded DESC")
    suspend fun getSongsNeedingMetadataEnrichment(): List<SongEntity>

    @Query(
        """
        INSERT OR IGNORE INTO playlist_song_cross_ref (playlistId, songId, addedAt)
        SELECT playlistId, :newSongId, addedAt
        FROM playlist_song_cross_ref
        WHERE songId = :oldSongId
        """
    )
    suspend fun copyPlaylistsToReplacement(oldSongId: Long, newSongId: Long)

    @Query("UPDATE play_history SET songId = :newSongId WHERE songId = :oldSongId")
    suspend fun remapPlayHistoryToReplacement(oldSongId: Long, newSongId: Long)

    @Query("DELETE FROM playlist_song_cross_ref WHERE songId = :oldSongId")
    suspend fun deletePlaylistLinksForSong(oldSongId: Long)

    @Transaction
    suspend fun replaceSongPreservingRelations(oldSongId: Long, replacement: SongEntity) {
        upsertSongs(listOf(replacement))
        copyPlaylistsToReplacement(oldSongId, replacement.id)
        remapPlayHistoryToReplacement(oldSongId, replacement.id)
        deletePlaylistLinksForSong(oldSongId)
    }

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
