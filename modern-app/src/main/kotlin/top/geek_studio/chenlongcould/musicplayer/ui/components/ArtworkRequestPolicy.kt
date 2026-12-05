package top.geek_studio.chenlongcould.musicplayer.ui.components

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI

internal const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024
internal const val MAX_ARTWORK_SIZE_PX = 1024

/** Images may be remote; audio fallback URIs must never use this download path. */
internal fun httpsArtworkUrl(value: String): String? =
    runCatching {
        require(value.length <= 8_192)
        val uri = URI(value)
        value.takeIf {
            uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
                uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535)
        }
    }.getOrNull()

/** Bound the longest edge, including very wide/tall images that would defeat an AND check. */
internal fun artworkSampleSize(width: Int, height: Int, requestedSize: Int): Int? {
    if (width <= 0 || height <= 0 || width.toLong() * height > 100_000_000L) return null
    val target = requestedSize.coerceIn(96, MAX_ARTWORK_SIZE_PX)
    var longestEdge = maxOf(width, height)
    var sample = 1
    while (longestEdge / 2 >= target) {
        longestEdge /= 2
        sample *= 2
    }
    return sample
}

/** Enforce byte and elapsed-time limits even when a response keeps sending tiny chunks. */
internal fun readArtworkBytes(
    input: InputStream,
    limit: Int = MAX_ARTWORK_BYTES,
    deadlineNs: Long = Long.MAX_VALUE,
): ByteArray {
    require(limit in 1..MAX_ARTWORK_BYTES)
    val output = ByteArrayOutputStream(minOf(limit, 32 * 1024))
    val buffer = ByteArray(8 * 1024)
    var total = 0
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        checkArtworkDeadline(deadlineNs)
        val read = input.read(buffer, 0, minOf(buffer.size, limit - total + 1))
        checkArtworkDeadline(deadlineNs)
        if (read < 0) break
        total += read
        if (total > limit) throw IOException("Artwork exceeds size limit")
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

internal fun checkArtworkDeadline(deadlineNs: Long) {
    if (deadlineNs != Long.MAX_VALUE && System.nanoTime() - deadlineNs >= 0L) {
        throw SocketTimeoutException("Artwork request timed out")
    }
}
