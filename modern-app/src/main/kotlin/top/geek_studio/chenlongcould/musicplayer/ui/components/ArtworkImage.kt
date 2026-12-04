package top.geek_studio.chenlongcould.musicplayer.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

@Composable
fun ArtworkImage(
    artworkUri: Uri?,
    fallbackUri: Uri?,
    seed: Long,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    glyphSize: Int = 48,
    requestSize: Dp = 256.dp,
    contentDescription: String? = null,
) {
    val context = LocalContext.current.applicationContext
    val requestSizePx = with(LocalDensity.current) {
        requestSize.roundToPx().coerceIn(96, MAX_ARTWORK_SIZE_PX)
    }
    val candidates = remember(artworkUri, fallbackUri) {
        // A stream URL can be a large audio file. Only the explicit artwork URL may use HTTPS.
        listOfNotNull(artworkUri, fallbackUri?.takeIf(::isLocalArtworkUri)).distinct()
    }
    val bitmap by key(candidates, requestSizePx) {
        produceState<Bitmap?>(null) {
            for (uri in candidates) {
                val image = ArtworkBitmapLoader.load(context, uri, requestSizePx)
                if (image != null) {
                    value = image
                    break
                }
            }
        }
    }

    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = contentDescription,
            modifier = modifier.clip(RoundedCornerShape(cornerRadius)),
            contentScale = ContentScale.Crop,
        )
    } else {
        ArtworkPlaceholder(seed, modifier, cornerRadius, glyphSize)
    }
}

private fun isLocalArtworkUri(uri: Uri): Boolean =
    uri.scheme == "content" || uri.scheme == "file" || uri.scheme == "android.resource"

private object ArtworkBitmapLoader {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            ((value.allocationByteCount + key.length * 2 + 1023) / 1024).coerceAtLeast(1)
    }
    private val failures = LruCache<String, Long>(128)
    // Fixed stripes coalesce identical requests without retaining a mutex for every visited song.
    private val requestLocks = Array(32) { Mutex() }
    private val permits = Semaphore(3)
    private val workers = ThreadPoolExecutor(
        3, 3, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(3),
        { task -> Thread(task, "acg-artwork").apply { isDaemon = true } },
    )
    private val deadlines = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "acg-artwork-deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    suspend fun load(context: Context, uri: Uri, requestSizePx: Int): Bitmap? {
        if (!isLocalArtworkUri(uri) && httpsArtworkUrl(uri.toString()) == null) return null
        val key = "$uri@$requestSizePx"
        return requestLocks[(key.hashCode() and Int.MAX_VALUE) % requestLocks.size].withLock {
            cache.get(key)?.let { return@withLock it }
            if ((failures.get(key) ?: 0L) > SystemClock.elapsedRealtime()) return@withLock null
            val bitmap = permits.withPermit { loadOnWorker(context, uri, requestSizePx) }
            if (bitmap != null) {
                cache.put(key, bitmap)
                failures.remove(key)
            } else {
                failures.put(key, SystemClock.elapsedRealtime() + 30_000L)
            }
            bitmap
        }
    }

    private suspend fun loadOnWorker(context: Context, uri: Uri, requestedSize: Int): Bitmap? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            val connection = AtomicReference<HttpsURLConnection?>()
            val future = try {
                workers.submit {
                    val bitmap = try {
                        if (!continuation.isActive) null
                        else if (uri.scheme.equals("https", ignoreCase = true)) {
                            downloadArtwork(uri.toString(), requestedSize, connection) { continuation.isActive }
                        } else {
                            loadLocalArtwork(context, uri, requestedSize, signal)
                        }
                    } catch (_: Exception) {
                        null
                    } catch (_: OutOfMemoryError) {
                        // A native decoder/provider may allocate before dimensions can be checked.
                        cache.evictAll()
                        null
                    }
                    if (continuation.isActive) continuation.resume(bitmap)
                }
            } catch (_: RejectedExecutionException) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                future.cancel(true)
                workers.remove(future as Runnable)
                runCatching { signal.cancel() }
                runCatching { connection.getAndSet(null)?.disconnect() }
            }
        }

    private fun downloadArtwork(
        location: String,
        requestedSize: Int,
        activeConnection: AtomicReference<HttpsURLConnection?>,
        isActive: () -> Boolean,
    ): Bitmap? {
        val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(20L)
        // Interrupt a blocking read at the same deadline used across the whole redirect chain.
        val timeout = deadlines.schedule(
            Runnable { runCatching { activeConnection.getAndSet(null)?.disconnect() } },
            20L, TimeUnit.SECONDS,
        )
        try {
            var currentUrl = location
            repeat(4) {
                checkArtworkDeadline(deadlineNs)
                if (!isActive() || httpsArtworkUrl(currentUrl) == null) return null
                val connection = URL(currentUrl).openConnection() as HttpsURLConnection
                activeConnection.set(connection)
                try {
                    if (!isActive()) return null
                    checkArtworkDeadline(deadlineNs)
                    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime()).coerceAtLeast(1L)
                    connection.connectTimeout = minOf(5_000L, remainingMs).toInt()
                    connection.readTimeout = minOf(8_000L, remainingMs).toInt()
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "image/*")
                    connection.setRequestProperty("User-Agent", "ACGPlayerX/2")
                    // Artwork is public metadata; never reuse a music-source session or bearer token.
                    connection.setRequestProperty("Cookie", "")
                    val status = connection.responseCode
                    if (status in setOf(301, 302, 303, 307, 308)) {
                        val redirect = connection.getHeaderField("Location") ?: return null
                        currentUrl = URL(URL(currentUrl), redirect).toExternalForm()
                        return@repeat
                    }
                    if (status != 200) return null
                    if (connection.contentLength > MAX_ARTWORK_BYTES) return null
                    val type = connection.contentType?.substringBefore(';')?.trim().orEmpty()
                    if (type.isNotEmpty() && !type.startsWith("image/", ignoreCase = true) &&
                        !type.equals("application/octet-stream", ignoreCase = true)
                    ) return null
                    val bytes = connection.inputStream.use { readArtworkBytes(it, deadlineNs = deadlineNs) }
                    if (!isActive()) return null
                    return decodeSampledByteArray(bytes, requestedSize)
                } finally {
                    activeConnection.compareAndSet(connection, null)
                    connection.disconnect()
                }
            }
            return null
        } finally {
            timeout.cancel(false)
        }
    }

    private fun loadLocalArtwork(
        context: Context,
        uri: Uri,
        requestedSize: Int,
        signal: CancellationSignal,
    ): Bitmap? {
        val thumbnail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content") {
            try {
                context.contentResolver.loadThumbnail(uri, Size(requestedSize, requestedSize), signal)
            } catch (_: Exception) { null }
        } else null
        if (thumbnail != null) return thumbnail
        signal.throwIfCanceled()

        // Probe only the decoder header; do not read megabytes from every audio fallback URI.
        val directImage = try { decodeLocalImage(context, uri, requestedSize) } catch (_: Exception) { null }
        if (directImage != null) return directImage
        signal.throwIfCanceled()

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val bytes = retriever.embeddedPicture ?: return null
            if (bytes.size > MAX_ARTWORK_BYTES) null else decodeSampledByteArray(bytes, requestedSize)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeLocalImage(context: Context, uri: Uri, requestedSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val sample = artworkSampleSize(bounds.outWidth, bounds.outHeight, requestedSize) ?: return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    }

    private fun decodeSampledByteArray(bytes: ByteArray, requestedSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sample = artworkSampleSize(bounds.outWidth, bounds.outHeight, requestedSize) ?: return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
