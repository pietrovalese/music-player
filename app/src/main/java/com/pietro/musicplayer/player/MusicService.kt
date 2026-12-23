package com.pietro.musicplayer.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.pietro.musicplayer.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

@OptIn(UnstableApi::class)
@AndroidEntryPoint
class MusicService : MediaLibraryService() {

    @Inject lateinit var autoMediaTree: AndroidAutoMediaTree

    private lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaLibrarySession
    private lateinit var bitmapLoader: AutoBitmapLoader
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val retriedMediaIds = mutableSetOf<String>()

    override fun onCreate() {
        super.onCreate()

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val mediaSourceFactory = DefaultMediaSourceFactory(this, TolerantAudioExtractorsFactory())

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, true) // gestisce audio focus automaticamente
            .setHandleAudioBecomingNoisy(true)          // pausa quando stacchi le cuffie
            .build()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    retriedMediaIds.clear()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val currentItem = player.currentMediaItem
                val mediaId = currentItem?.mediaId ?: return
                val currentUri = currentItem.localConfiguration?.uri ?: currentItem.requestMetadata.mediaUri
                Log.w(
                    TAG,
                    "Playback error (${error.errorCodeName}) for mediaId=$mediaId uri=$currentUri",
                    error
                )

                if (currentUri?.scheme == "content" && retriedMediaIds.add(mediaId)) {
                    val fileUri = resolveDirectFileUri(currentUri)
                    if (fileUri != null) {
                        Log.i(TAG, "Retrying mediaId=$mediaId via direct file URI: $fileUri")
                        val fallbackItem = currentItem.buildUpon()
                            .setUri(fileUri)
                            .setRequestMetadata(
                                currentItem.requestMetadata.buildUpon()
                                    .setMediaUri(fileUri)
                                    .build()
                            )
                            .build()
                        val index = player.currentMediaItemIndex
                        if (index in 0 until player.mediaItemCount) {
                            player.replaceMediaItem(index, fallbackItem)
                            player.prepare()
                            player.play()
                        }
                    }
                }
            }
        })

        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val sessionExtras = Bundle().apply {
            putBoolean(AndroidAutoMediaTree.EXTRA_CONTENT_STYLE_SUPPORTED, true)
            putBoolean(AndroidAutoMediaTree.EXTRA_SEARCH_SUPPORTED, true)
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
        }

        bitmapLoader = AutoBitmapLoader(this)
        mediaSession = MediaLibrarySession.Builder(this, player, MusicLibraryCallback())
            .setSessionActivity(pendingIntent)
            .setSessionExtras(sessionExtras)
            .setBitmapLoader(bitmapLoader)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession =
        mediaSession

    override fun onDestroy() {
        serviceScope.cancel()
        mediaSession.release()
        bitmapLoader.release()
        player.release()
        super.onDestroy()
    }

    private fun resolveDirectFileUri(contentUri: Uri): Uri? {
        return try {
            contentResolver.query(
                contentUri,
                arrayOf(MediaStore.Audio.Media.DATA),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val path = cursor.getString(0)
                    if (!path.isNullOrBlank()) {
                        val file = File(path)
                        if (file.exists() && file.canRead()) {
                            return Uri.fromFile(file)
                        }
                    }
                }
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve direct file URI for $contentUri", e)
            null
        }
    }

    private fun <T> asyncFuture(
        fallback: (() -> T)? = null,
        block: suspend () -> T
    ): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch {
            try {
                future.set(block())
            } catch (e: Exception) {
                Log.w(TAG, "MediaLibrary callback error", e)
                if (fallback != null) {
                    future.set(fallback())
                } else {
                    future.setException(e)
                }
            }
        }
        return future
    }

    private inner class MusicLibraryCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .build()

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val isRecent = params?.isRecent == true
            val rootItem = if (isRecent) {
                autoMediaTree.getRecentRootItem()
            } else {
                autoMediaTree.getRootItem()
            }
            val rootParams = LibraryParams.Builder()
                .setRecent(isRecent)
                .setExtras(Bundle(rootItem.mediaMetadata.extras ?: Bundle()))
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = asyncFuture(
            fallback = { LibraryResult.ofItemList(emptyList(), params) }
        ) {
            val children = autoMediaTree.getChildren(parentId, page, pageSize)
            LibraryResult.ofItemList(children, params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> = asyncFuture(
            fallback = { LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) }
        ) {
            val item = autoMediaTree.getItem(mediaId)
            if (item != null) {
                LibraryResult.ofItem(item, null)
            } else {
                LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> = asyncFuture(
            fallback = { LibraryResult.ofVoid(params) }
        ) {
            val count = autoMediaTree.search(query, 0, AndroidAutoMediaTree.MAX_PAGE_SIZE).size
            session.notifySearchResultChanged(browser, query, count, params)
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = asyncFuture(
            fallback = { LibraryResult.ofItemList(emptyList(), params) }
        ) {
            val results = autoMediaTree.search(query, page, pageSize)
            LibraryResult.ofItemList(results, params)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> = asyncFuture(
            fallback = { mediaItems }
        ) {
            autoMediaTree.resolveAddedItems(mediaItems)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaItemsWithStartPosition> = asyncFuture(
            fallback = {
                MediaItemsWithStartPosition(
                    mediaItems,
                    startIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0)),
                    startPositionMs.coerceAtLeast(0L)
                )
            }
        ) {
            autoMediaTree.resolvePlaybackQueue(mediaItems, startIndex, startPositionMs)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaItemsWithStartPosition> = asyncFuture(
            fallback = { MediaItemsWithStartPosition(emptyList(), 0, 0L) }
        ) {
            autoMediaTree.buildResumptionQueue()
        }
    }

    companion object {
        private const val TAG = "MusicService"
    }
}
