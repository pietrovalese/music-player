package com.pietro.musicplayer.player

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Bounded, fast [BitmapLoader] tuned for Android Auto:
 * - Renders `android.resource://` vector drawables (used for root tab icons).
 * - Downsamples local and remote album art to at most [MAX_ARTWORK_PX] px using RGB_565.
 * - Uses strict network timeouts, an in-memory LRU cache, and a negative cache so legacy
 *   MediaBrowserService clients never hang or trigger Binder timeouts.
 */
@OptIn(UnstableApi::class)
class AutoBitmapLoader(
    private val context: Context
) : BitmapLoader {

    private val executor: ListeningExecutorService =
        MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(THREAD_COUNT))

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val failedUris = LinkedHashSet<String>()

    override fun supportsMimeType(mimeType: String): Boolean =
        Util.isBitmapFactorySupportedMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        executor.submit(Callable {
            decodeSampledBitmap(data)
        })

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val key = uri.toString()
        cache.get(key)?.let { cached ->
            if (!cached.isRecycled) {
                return Futures.immediateFuture(cached)
            } else {
                cache.remove(key)
            }
        }
        synchronized(failedUris) {
            if (failedUris.contains(key)) {
                return Futures.immediateFailedFuture(IOException("Previously failed bitmap URI: $key"))
            }
        }

        return executor.submit(Callable {
            try {
                val bitmap = loadBitmapSync(uri)
                cache.put(key, bitmap)
                bitmap
            } catch (e: Exception) {
                recordFailure(key)
                if (e is IOException) throw e else throw IOException("Failed to load bitmap: $key", e)
            }
        })
    }

    fun release() {
        executor.shutdownNow()
        cache.evictAll()
        synchronized(failedUris) {
            failedUris.clear()
        }
    }

    private fun recordFailure(key: String) {
        synchronized(failedUris) {
            if (failedUris.size >= MAX_FAILED_CACHE_SIZE) {
                val iterator = failedUris.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            failedUris.add(key)
        }
    }

    private fun loadBitmapSync(uri: Uri): Bitmap {
        return when (uri.scheme?.lowercase()) {
            ContentResolver.SCHEME_ANDROID_RESOURCE -> loadResourceBitmap(uri)
            ContentResolver.SCHEME_CONTENT -> loadContentBitmap(uri)
            ContentResolver.SCHEME_FILE -> loadFileBitmap(uri)
            "http", "https" -> loadRemoteBitmap(uri)
            else -> throw IOException("Unsupported URI scheme: ${uri.scheme}")
        }
    }

    private fun loadResourceBitmap(uri: Uri): Bitmap {
        val resId = resolveResourceId(uri)
            ?: throw IOException("Could not resolve resource ID for $uri")
        val drawable = ContextCompat.getDrawable(context, resId)
            ?: throw IOException("Drawable not found for $uri")
        val bitmap = Bitmap.createBitmap(VECTOR_ICON_PX, VECTOR_ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, VECTOR_ICON_PX, VECTOR_ICON_PX)
        drawable.draw(canvas)
        return bitmap
    }

    private fun resolveResourceId(uri: Uri): Int? {
        val segments = uri.pathSegments
        val packageName = uri.authority?.takeIf { it.isNotBlank() } ?: context.packageName
        return when (segments.size) {
            1 -> segments[0].toIntOrNull()
            2 -> {
                val resId = context.resources.getIdentifier(segments[1], segments[0], packageName)
                resId.takeIf { it != 0 }
            }
            else -> null
        }
    }

    private fun loadContentBitmap(uri: Uri): Bitmap {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open content URI: $uri")
        val bytes = stream.use { readBoundedBytes(it) }
        return decodeSampledBitmap(bytes)
    }

    private fun loadFileBitmap(uri: Uri): Bitmap {
        val path = uri.path ?: throw IOException("Missing file path in URI: $uri")
        val bytes = FileInputStream(path).use { readBoundedBytes(it) }
        return decodeSampledBitmap(bytes)
    }

    private fun loadRemoteBitmap(uri: Uri): Bitmap {
        val connection = (URL(uri.toString()).openConnection() as? HttpURLConnection)
            ?: throw IOException("Unable to open HTTP connection: $uri")
        connection.connectTimeout = NETWORK_TIMEOUT_MS
        connection.readTimeout = NETWORK_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        return try {
            connection.connect()
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code for $uri")
            }
            val bytes = connection.inputStream.use { readBoundedBytes(it) }
            decodeSampledBitmap(bytes)
        } finally {
            connection.disconnect()
        }
    }

    private fun readBoundedBytes(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > MAX_DOWNLOAD_BYTES) {
                throw IOException("Artwork exceeds max allowed size ($MAX_DOWNLOAD_BYTES bytes)")
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun decodeSampledBitmap(data: ByteArray): Bitmap {
        if (data.isEmpty()) {
            throw IOException("Empty bitmap data")
        }
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Invalid bitmap dimensions")
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_ARTWORK_PX)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
            ?: throw IOException("BitmapFactory failed to decode bytes")
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxSize: Int): Int {
        var sampleSize = 1
        while ((width / sampleSize) > maxSize || (height / sampleSize) > maxSize) {
            sampleSize *= 2
        }
        return sampleSize
    }

    companion object {
        private const val THREAD_COUNT = 4
        private const val MAX_CACHE_BYTES = 8 * 1024 * 1024
        private const val MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024
        private const val MAX_FAILED_CACHE_SIZE = 500
        private const val MAX_ARTWORK_PX = 256
        private const val VECTOR_ICON_PX = 128
        private const val NETWORK_TIMEOUT_MS = 2_500
    }
}
