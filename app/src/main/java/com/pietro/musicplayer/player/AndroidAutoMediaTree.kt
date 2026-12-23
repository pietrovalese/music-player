package com.pietro.musicplayer.player

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.pietro.musicplayer.R
import com.pietro.musicplayer.data.db.PlayHistoryDao
import com.pietro.musicplayer.data.db.PlaylistDao
import com.pietro.musicplayer.data.db.SongDao
import com.pietro.musicplayer.data.mapper.toDomain
import com.pietro.musicplayer.data.scanner.MediaStoreScanner
import com.pietro.musicplayer.domain.metadata.GenreNormalizer
import com.pietro.musicplayer.domain.model.Song
import com.pietro.musicplayer.domain.recommendation.RecommendationEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds the browsable, searchable Media3 tree exposed to Android Auto and bridges tapped
 * items into context-aware playback queues compatible with the phone UI.
 */
@OptIn(UnstableApi::class)
@Singleton
class AndroidAutoMediaTree @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scanner: MediaStoreScanner,
    private val songDao: SongDao,
    private val playlistDao: PlaylistDao,
    private val playHistoryDao: PlayHistoryDao
) {

    fun getRootItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Spotify")
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(buildRootExtras())
                    .build()
            )
            .build()

    fun getRecentRootItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(RECENT_ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Ascoltati di recente")
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(buildRootExtras())
                    .build()
            )
            .build()

    private fun buildRootExtras(): Bundle = Bundle().apply {
        putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
        putBoolean(EXTRA_SEARCH_SUPPORTED, true)
        putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        )
        putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        )
    }

    suspend fun getChildren(parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        val allItems: List<MediaItem> = when {
            parentId == ROOT_ID -> listOf(
                browsableItem(TAB_HOME, "Per te", "Mix ed elementi recenti", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, drawableUri(R.drawable.ic_auto_home)),
                browsableItem(TAB_PLAYLISTS, "Playlist", "Le tue playlist e preferiti", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, drawableUri(R.drawable.ic_auto_playlists)),
                browsableItem(TAB_LIBRARY, "Libreria", "Artisti, album e generi", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, drawableUri(R.drawable.ic_auto_library)),
                browsableItem(TAB_SONGS, "Brani", "Tutti i tuoi brani locali", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, drawableUri(R.drawable.ic_auto_songs))
            )

            parentId == RECENT_ROOT_ID -> {
                val songs = loadAllSongs()
                val history = playHistoryDao.getAllPlayHistoryOnce()
                val recent = RecommendationEngine.computeSnapshot(songs, history).recentSongs
                val items = if (recent.isNotEmpty()) {
                    recent
                } else {
                    (songs.filter { it.isFavorite } + songs).distinctBy { it.id }.take(20)
                }
                items.map { it.toBrowsablePlayableItem(NODE_RECENT) }
            }

            parentId == TAB_HOME -> buildHomeTabItems()
            parentId == TAB_PLAYLISTS -> buildPlaylistsTabItems()
            parentId == TAB_LIBRARY -> buildLibraryTabItems()
            parentId == TAB_SONGS -> {
                val songs = loadAllSongs()
                songs.map { it.toBrowsablePlayableItem(NODE_ALL_SONGS) }
            }

            parentId == NODE_ALL_SONGS -> {
                loadAllSongs().map { it.toBrowsablePlayableItem(NODE_ALL_SONGS) }
            }

            parentId == NODE_FAVORITES -> {
                loadAllSongs()
                    .filter { it.isFavorite }
                    .map { it.toBrowsablePlayableItem(NODE_FAVORITES) }
            }

            parentId == NODE_RECENT -> {
                val songs = loadAllSongs()
                val history = playHistoryDao.getAllPlayHistoryOnce()
                val recent = RecommendationEngine.computeSnapshot(songs, history).recentSongs
                recent.map { it.toBrowsablePlayableItem(NODE_RECENT) }
            }

            parentId == NODE_ARTISTS -> buildArtistFolders()
            parentId == NODE_ALBUMS -> buildAlbumFolders()
            parentId == NODE_GENRES -> buildGenreFolders()

            parentId.startsWith(PREFIX_MIX) ||
                parentId.startsWith(PREFIX_PLAYLIST) ||
                parentId.startsWith(PREFIX_ARTIST) ||
                parentId.startsWith(PREFIX_ALBUM) ||
                parentId.startsWith(PREFIX_GENRE) -> {
                resolveSongsForContainer(parentId).map { it.toBrowsablePlayableItem(parentId) }
            }

            else -> emptyList()
        }

        return paginate(allItems, page, pageSize)
    }

    suspend fun getItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT_ID) return getRootItem()
        if (mediaId == RECENT_ROOT_ID) return getRecentRootItem()
        parsePlayableId(mediaId)?.let { (containerId, songId) ->
            val song = resolveSongsForContainer(containerId).firstOrNull { it.id == songId }
                ?: loadAllSongs().firstOrNull { it.id == songId }
            return song?.toBrowsablePlayableItem(containerId)
        }
        return when (mediaId) {
            TAB_HOME -> browsableItem(TAB_HOME, "Per te", "Mix ed elementi recenti", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, drawableUri(R.drawable.ic_auto_home))
            TAB_PLAYLISTS -> browsableItem(TAB_PLAYLISTS, "Playlist", "Le tue playlist e preferiti", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, drawableUri(R.drawable.ic_auto_playlists))
            TAB_LIBRARY -> browsableItem(TAB_LIBRARY, "Libreria", "Artisti, album e generi", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, drawableUri(R.drawable.ic_auto_library))
            TAB_SONGS -> browsableItem(TAB_SONGS, "Brani", "Tutti i tuoi brani locali", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, drawableUri(R.drawable.ic_auto_songs))
            NODE_FAVORITES -> browsableItem(NODE_FAVORITES, "Brani che ti piacciono", "I tuoi preferiti", MediaMetadata.MEDIA_TYPE_PLAYLIST)
            NODE_RECENT -> browsableItem(NODE_RECENT, "Ascoltati di recente", "Ultime riproduzioni", MediaMetadata.MEDIA_TYPE_PLAYLIST)
            NODE_ALL_SONGS -> browsableItem(NODE_ALL_SONGS, "Tutti i brani", null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            NODE_ARTISTS -> browsableItem(NODE_ARTISTS, "Artisti", null, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS)
            NODE_ALBUMS -> browsableItem(NODE_ALBUMS, "Album", null, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS)
            NODE_GENRES -> browsableItem(NODE_GENRES, "Generi", null, MediaMetadata.MEDIA_TYPE_FOLDER_GENRES)
            else -> {
                val numericId = mediaId.toLongOrNull()
                if (numericId != null) {
                    loadAllSongs().firstOrNull { it.id == numericId }?.toBrowsablePlayableItem(NODE_ALL_SONGS)
                } else {
                    null
                }
            }
        }
    }

    suspend fun search(query: String, page: Int, pageSize: Int): List<MediaItem> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val songs = loadAllSongs()
        val playlists = playlistDao.getAllPlaylistsWithSongsOnce()
        val results = mutableListOf<MediaItem>()

        songs.asSequence()
            .filter {
                it.title.contains(clean, ignoreCase = true) ||
                    it.artist.contains(clean, ignoreCase = true) ||
                    it.album.contains(clean, ignoreCase = true)
            }
            .take(50)
            .forEach { song ->
                results.add(song.toBrowsablePlayableItem(NODE_ALL_SONGS))
            }

        songs.asSequence()
            .map { it.artist }
            .distinctBy { artistKey(it) }
            .filter { it.contains(clean, ignoreCase = true) }
            .take(15)
            .forEach { artist ->
                results.add(
                    browsableItem(
                        id = "$PREFIX_ARTIST${artistKey(artist)}",
                        title = artist,
                        subtitle = "Artista",
                        mediaType = MediaMetadata.MEDIA_TYPE_ARTIST
                    )
                )
            }

        playlists.asSequence()
            .filter { it.playlist.name.contains(clean, ignoreCase = true) }
            .take(15)
            .forEach { playlistWithSongs ->
                results.add(
                    browsableItem(
                        id = "$PREFIX_PLAYLIST${playlistWithSongs.playlist.id}",
                        title = playlistWithSongs.playlist.name,
                        subtitle = "${playlistWithSongs.songs.size} brani",
                        mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST
                    )
                )
            }

        return paginate(results, page, pageSize)
    }

    suspend fun resolvePlaybackQueue(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): MediaItemsWithStartPosition {
        if (mediaItems.isEmpty()) {
            return MediaItemsWithStartPosition(emptyList(), 0, 0L)
        }

        // Single item request from Android Auto (tree tap or voice search)
        if (mediaItems.size == 1) {
            val single = mediaItems.first()
            val parsed = parsePlayableId(single.mediaId)
            if (parsed != null) {
                val (containerId, songId) = parsed
                val containerSongs = resolveSongsForContainer(containerId)
                    .ifEmpty { loadAllSongs() }
                val targetIndex = containerSongs.indexOfFirst { it.id == songId }.takeIf { it >= 0 } ?: 0
                val (windowSongs, localIndex) = windowAroundIndex(containerSongs, targetIndex)
                val queueItems = windowSongs.map { it.toQueueMediaItem() }
                return MediaItemsWithStartPosition(
                    queueItems,
                    localIndex,
                    startPositionMs.coerceAtLeast(0L)
                )
            }

            // Voice command search fallback ("Riproduci ...")
            val voiceQuery = single.requestMetadata.searchQuery?.trim()
            if (!voiceQuery.isNullOrEmpty()) {
                val allSongs = loadAllSongs()
                val matches = allSongs.filter {
                    it.title.contains(voiceQuery, ignoreCase = true) ||
                        it.artist.contains(voiceQuery, ignoreCase = true) ||
                        it.album.contains(voiceQuery, ignoreCase = true) ||
                        (it.genre?.contains(voiceQuery, ignoreCase = true) == true)
                }
                val source = if (matches.isNotEmpty()) matches else allSongs
                val (windowSongs, _) = windowAroundIndex(source, 0)
                return MediaItemsWithStartPosition(
                    windowSongs.map { it.toQueueMediaItem() },
                    0,
                    0L
                )
            }

            // Single container ID passed as playable
            if (single.mediaId.startsWith(PREFIX_PLAYLIST) ||
                single.mediaId.startsWith(PREFIX_MIX) ||
                single.mediaId.startsWith(PREFIX_ARTIST) ||
                single.mediaId.startsWith(PREFIX_ALBUM) ||
                single.mediaId.startsWith(PREFIX_GENRE) ||
                single.mediaId == NODE_FAVORITES ||
                single.mediaId == NODE_RECENT
            ) {
                val songs = resolveSongsForContainer(single.mediaId)
                val (windowSongs, _) = windowAroundIndex(songs, 0)
                return MediaItemsWithStartPosition(
                    windowSongs.map { it.toQueueMediaItem() },
                    0,
                    0L
                )
            }
        }

        // Standard phone PlayerController queue (multiple items or plain numeric IDs with URIs)
        val resolved = mediaItems.map { item ->
            val resolvedUri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
            if (resolvedUri != null) {
                item.buildUpon().setUri(resolvedUri).build()
            } else {
                item
            }
        }
        val safeStartIndex = startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0))
        return MediaItemsWithStartPosition(
            resolved,
            safeStartIndex,
            startPositionMs.coerceAtLeast(0L)
        )
    }

    suspend fun resolveAddedItems(mediaItems: List<MediaItem>): List<MediaItem> {
        if (mediaItems.isEmpty()) return emptyList()
        val resolved = mutableListOf<MediaItem>()
        for (item in mediaItems) {
            val parsed = parsePlayableId(item.mediaId)
            val voiceQuery = item.requestMetadata.searchQuery?.trim()
            val resolvedUri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
            when {
                parsed != null -> {
                    val (containerId, songId) = parsed
                    val song = resolveSongsForContainer(containerId).firstOrNull { it.id == songId }
                        ?: loadAllSongs().firstOrNull { it.id == songId }
                    if (song != null) resolved.add(song.toQueueMediaItem())
                }
                !voiceQuery.isNullOrEmpty() -> {
                    val allSongs = loadAllSongs()
                    val matches = allSongs.filter {
                        it.title.contains(voiceQuery, ignoreCase = true) ||
                            it.artist.contains(voiceQuery, ignoreCase = true) ||
                            it.album.contains(voiceQuery, ignoreCase = true) ||
                            (it.genre?.contains(voiceQuery, ignoreCase = true) == true)
                    }
                    val source = if (matches.isNotEmpty()) matches else allSongs
                    val (windowSongs, _) = windowAroundIndex(source, 0)
                    resolved.addAll(windowSongs.map { it.toQueueMediaItem() })
                }
                isContainerId(item.mediaId) -> {
                    val (windowSongs, _) = windowAroundIndex(resolveSongsForContainer(item.mediaId), 0)
                    resolved.addAll(windowSongs.map { it.toQueueMediaItem() })
                }
                resolvedUri != null -> {
                    resolved.add(item.buildUpon().setUri(resolvedUri).build())
                }
                else -> {
                    val numericId = item.mediaId.toLongOrNull()
                    val song = if (numericId != null) {
                        loadAllSongs().firstOrNull { it.id == numericId }
                    } else null
                    resolved.add(song?.toQueueMediaItem() ?: item)
                }
            }
        }
        return resolved
    }

    suspend fun buildResumptionQueue(): MediaItemsWithStartPosition {
        val allSongs = loadAllSongs()
        if (allSongs.isEmpty()) {
            return MediaItemsWithStartPosition(emptyList(), 0, 0L)
        }
        val history = playHistoryDao.getAllPlayHistoryOnce()
        val snapshot = RecommendationEngine.computeSnapshot(allSongs, history)
        val ordered = (snapshot.recentSongs + allSongs.filter { it.isFavorite } + allSongs)
            .distinctBy { it.id }
            .take(MAX_QUEUE_WINDOW)
        return MediaItemsWithStartPosition(
            ordered.map { it.toQueueMediaItem() },
            0,
            0L
        )
    }

    private suspend fun buildHomeTabItems(): List<MediaItem> {
        val songs = loadAllSongs()
        val history = playHistoryDao.getAllPlayHistoryOnce()
        val snapshot = RecommendationEngine.computeSnapshot(songs, history)
        val items = mutableListOf<MediaItem>()

        val favCount = songs.count { it.isFavorite }
        items.add(
            browsableItem(
                id = NODE_FAVORITES,
                title = "Brani che ti piacciono",
                subtitle = "$favCount brani",
                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST
            )
        )
        if (snapshot.recentSongs.isNotEmpty()) {
            items.add(
                browsableItem(
                    id = NODE_RECENT,
                    title = "Ascoltati di recente",
                    subtitle = "${snapshot.recentSongs.size} brani",
                    mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    artworkUri = snapshot.recentSongs.firstNotNullOfOrNull { it.albumArtUri }
                )
            )
        }
        (snapshot.dailyMixes + snapshot.madeForYou).forEach { mix ->
            items.add(
                browsableItem(
                    id = "$PREFIX_MIX${mix.id}",
                    title = mix.title,
                    subtitle = mix.subtitle,
                    mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    artworkUri = mix.artworkUri
                )
            )
        }
        return items
    }

    private suspend fun buildPlaylistsTabItems(): List<MediaItem> {
        val songs = loadAllSongs()
        val playlists = playlistDao.getAllPlaylistsWithSongsOnce()
        val items = mutableListOf<MediaItem>()
        items.add(
            browsableItem(
                id = NODE_FAVORITES,
                title = "Brani che ti piacciono",
                subtitle = "${songs.count { it.isFavorite }} brani",
                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST
            )
        )
        playlists.forEach { playlistWithSongs ->
            val firstArt = playlistWithSongs.songs
                .map { it.toDomain() }
                .firstNotNullOfOrNull { it.albumArtUri }
            items.add(
                browsableItem(
                    id = "$PREFIX_PLAYLIST${playlistWithSongs.playlist.id}",
                    title = playlistWithSongs.playlist.name,
                    subtitle = "${playlistWithSongs.songs.size} brani",
                    mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    artworkUri = firstArt
                )
            )
        }
        return items
    }

    private fun buildLibraryTabItems(): List<MediaItem> = listOf(
        browsableItem(NODE_ARTISTS, "Artisti", "Sfoglia per artista", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
        browsableItem(NODE_ALBUMS, "Album", "Sfoglia per album", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
        browsableItem(NODE_GENRES, "Generi", "Sfoglia per genere", MediaMetadata.MEDIA_TYPE_FOLDER_GENRES),
        browsableItem(NODE_FAVORITES, "Preferiti", "Brani che ti piacciono", MediaMetadata.MEDIA_TYPE_PLAYLIST),
        browsableItem(NODE_ALL_SONGS, "Tutti i brani", "Libreria completa", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
    )

    private suspend fun buildArtistFolders(): List<MediaItem> =
        loadAllSongs()
            .groupBy { artistKey(it.artist) }
            .entries
            .sortedBy { it.key }
            .map { (key, artistSongs) ->
                val displayName = artistSongs
                    .groupingBy { it.artist.trim() }
                    .eachCount()
                    .maxByOrNull { it.value }
                    ?.key
                    ?: artistSongs.first().artist
                browsableItem(
                    id = "$PREFIX_ARTIST$key",
                    title = displayName,
                    subtitle = "${artistSongs.size} brani",
                    mediaType = MediaMetadata.MEDIA_TYPE_ARTIST,
                    artworkUri = artistSongs.firstNotNullOfOrNull { it.albumArtUri }
                )
            }

    private suspend fun buildAlbumFolders(): List<MediaItem> =
        loadAllSongs()
            .groupBy { albumGroupKey(it) }
            .entries
            .sortedBy { it.value.first().album.lowercase(Locale.ROOT) }
            .map { (key, albumSongs) ->
                val first = albumSongs.first()
                browsableItem(
                    id = "$PREFIX_ALBUM$key",
                    title = first.album,
                    subtitle = first.artist,
                    mediaType = MediaMetadata.MEDIA_TYPE_ALBUM,
                    artworkUri = albumSongs.firstNotNullOfOrNull { it.albumArtUri }
                )
            }

    private suspend fun buildGenreFolders(): List<MediaItem> =
        loadAllSongs()
            .mapNotNull { song -> GenreNormalizer.normalize(song.genre)?.let { it to song } }
            .groupBy({ it.first }, { it.second })
            .entries
            .sortedByDescending { it.value.size }
            .map { (genreName, genreSongs) ->
                browsableItem(
                    id = "$PREFIX_GENRE$genreName",
                    title = genreName,
                    subtitle = "${genreSongs.size} brani",
                    mediaType = MediaMetadata.MEDIA_TYPE_GENRE,
                    artworkUri = genreSongs.firstNotNullOfOrNull { it.albumArtUri }
                )
            }

    private suspend fun resolveSongsForContainer(containerId: String): List<Song> {
        return when {
            containerId == NODE_ALL_SONGS || containerId == TAB_SONGS -> loadAllSongs()
            containerId == NODE_FAVORITES -> loadAllSongs().filter { it.isFavorite }
            containerId == NODE_RECENT -> {
                val songs = loadAllSongs()
                val history = playHistoryDao.getAllPlayHistoryOnce()
                RecommendationEngine.computeSnapshot(songs, history).recentSongs
            }
            containerId.startsWith(PREFIX_MIX) -> {
                val mixId = containerId.removePrefix(PREFIX_MIX)
                val songs = loadAllSongs()
                val history = playHistoryDao.getAllPlayHistoryOnce()
                val snapshot = RecommendationEngine.computeSnapshot(songs, history)
                (snapshot.dailyMixes + snapshot.madeForYou).firstOrNull { it.id == mixId }?.songs.orEmpty()
            }
            containerId.startsWith(PREFIX_PLAYLIST) -> {
                val playlistId = containerId.removePrefix(PREFIX_PLAYLIST).toLongOrNull() ?: return emptyList()
                playlistDao.getAllPlaylistsWithSongsOnce()
                    .firstOrNull { it.playlist.id == playlistId }
                    ?.songs
                    ?.map { it.toDomain() }
                    .orEmpty()
            }
            containerId.startsWith(PREFIX_ARTIST) -> {
                val targetKey = containerId.removePrefix(PREFIX_ARTIST)
                loadAllSongs().filter { artistKey(it.artist) == targetKey }
            }
            containerId.startsWith(PREFIX_ALBUM) -> {
                val targetKey = containerId.removePrefix(PREFIX_ALBUM)
                loadAllSongs()
                    .filter { albumGroupKey(it) == targetKey }
                    .sortedWith(compareBy<Song> { it.trackNumber ?: Int.MAX_VALUE }.thenBy { it.title })
            }
            containerId.startsWith(PREFIX_GENRE) -> {
                val targetGenre = containerId.removePrefix(PREFIX_GENRE)
                loadAllSongs().filter { GenreNormalizer.normalize(it.genre) == targetGenre }
            }
            else -> emptyList()
        }
    }

    private suspend fun loadAllSongs(): List<Song> {
        val dbSongs = songDao.getAllSongsOnce().map { it.toDomain() }
        if (dbSongs.isNotEmpty()) return dbSongs
        return runCatching { scanner.getAllSongs() }.getOrDefault(emptyList())
    }

    private fun drawableUri(@DrawableRes resId: Int): Uri =
        Uri.parse("android.resource://${context.packageName}/drawable/${context.resources.getResourceEntryName(resId)}")

    private fun isContainerId(mediaId: String): Boolean =
        mediaId.startsWith(PREFIX_PLAYLIST) ||
            mediaId.startsWith(PREFIX_MIX) ||
            mediaId.startsWith(PREFIX_ARTIST) ||
            mediaId.startsWith(PREFIX_ALBUM) ||
            mediaId.startsWith(PREFIX_GENRE) ||
            mediaId == NODE_FAVORITES ||
            mediaId == NODE_RECENT

    private fun browsableItem(
        id: String,
        title: String,
        subtitle: String?,
        mediaType: Int,
        artworkUri: Uri? = null
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setArtworkUri(artworkUri)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(mediaType)
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun Song.toBrowsablePlayableItem(containerId: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(encodePlayableId(containerId, id))
            .setUri(uri)
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setMediaUri(uri)
                    .build()
            )
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setArtworkUri(albumArtUri)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()

    // Uses numeric song ID so phone UI (PlayerController / MiniPlayer / History) stays 100% in sync.
    private fun Song.toQueueMediaItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(uri)
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setMediaUri(uri)
                    .build()
            )
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setArtworkUri(albumArtUri)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()

    private fun artistKey(artist: String): String = artist.trim().lowercase(Locale.ROOT)

    private fun albumGroupKey(song: Song): String =
        if (song.albumId > 0L) "id_${song.albumId}"
        else "name_${song.album.trim().lowercase(Locale.ROOT)}_${artistKey(song.artist)}"

    companion object {
        const val ROOT_ID = "auto_root"
        const val RECENT_ROOT_ID = "auto_recent_root"
        const val TAB_HOME = "tab_home"
        const val TAB_PLAYLISTS = "tab_playlists"
        const val TAB_LIBRARY = "tab_library"
        const val TAB_SONGS = "tab_songs"

        const val NODE_FAVORITES = "node_favorites"
        const val NODE_RECENT = "node_recent"
        const val NODE_ALL_SONGS = "node_all_songs"
        const val NODE_ARTISTS = "node_artists"
        const val NODE_ALBUMS = "node_albums"
        const val NODE_GENRES = "node_genres"

        const val PREFIX_MIX = "MIX:"
        const val PREFIX_PLAYLIST = "PLAYLIST:"
        const val PREFIX_ARTIST = "ARTIST:"
        const val PREFIX_ALBUM = "ALBUM:"
        const val PREFIX_GENRE = "GENRE:"
        const val PREFIX_PLAY = "PLAY:"

        const val EXTRA_CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
        const val MAX_PAGE_SIZE = 100
        const val MAX_QUEUE_WINDOW = 50

        fun encodePlayableId(containerId: String, songId: Long): String =
            "$PREFIX_PLAY$containerId|$songId"

        fun parsePlayableId(mediaId: String): Pair<String, Long>? {
            if (!mediaId.startsWith(PREFIX_PLAY)) return null
            val payload = mediaId.removePrefix(PREFIX_PLAY)
            val sep = payload.lastIndexOf('|')
            if (sep <= 0 || sep >= payload.lastIndex) return null
            val containerId = payload.substring(0, sep)
            val songId = payload.substring(sep + 1).toLongOrNull() ?: return null
            return containerId to songId
        }

        fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (items.isEmpty() || page < 0 || pageSize <= 0) return emptyList()
            val effectiveSize = pageSize.coerceAtMost(MAX_PAGE_SIZE)
            val from = page.toLong() * effectiveSize.toLong()
            if (from >= items.size) return emptyList()
            val start = from.toInt()
            val end = (start + effectiveSize).coerceAtMost(items.size)
            return items.subList(start, end)
        }

        fun <T> windowAroundIndex(
            items: List<T>,
            targetIndex: Int,
            windowSize: Int = MAX_QUEUE_WINDOW
        ): Pair<List<T>, Int> {
            if (items.isEmpty()) return emptyList<T>() to 0
            val safeTarget = targetIndex.coerceIn(0, items.lastIndex)
            if (items.size <= windowSize) return items to safeTarget
            val half = windowSize / 2
            val start = (safeTarget - half).coerceIn(0, items.size - windowSize)
            val end = (start + windowSize).coerceAtMost(items.size)
            return items.subList(start, end) to (safeTarget - start)
        }
    }
}
