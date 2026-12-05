package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import top.geek_studio.chenlongcould.musicplayer.sources.SourceException
import top.geek_studio.chenlongcould.musicplayer.sources.SourceLocator
import top.geek_studio.chenlongcould.musicplayer.sources.SourceRepository

/** Keep identity attached to a resolver failure, including through Media3's IOException wrappers. */
internal class SourceResolutionException(
    val locator: SourceLocator,
    val playbackKey: String,
    val requestId: Long,
    val failure: SourceException,
) : IOException(failure.message, failure)

internal data class SourceResolutionStatus(
    val playbackKey: String,
    val mediaId: String,
    val requestId: Long,
    val resolved: Boolean,
    val preview: Boolean = false,
    val error: String? = null,
)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun sourceMediaDataSourceFactory(
    context: Context,
    repository: SourceRepository,
    onResolved: (SourceResolutionStatus) -> Unit,
): DataSource.Factory {
    val httpFactory = DefaultHttpDataSource.Factory()
        .setUserAgent("ACGPlayerX/2")
        .setConnectTimeoutMs(10_000)
        .setReadTimeoutMs(15_000)
        .setAllowCrossProtocolRedirects(false)
    val upstream = DefaultDataSource.Factory(context, httpFactory)
    val requestIds = AtomicLong()
    return ResolvingDataSource.Factory(upstream) { dataSpec ->
        if (dataSpec.uri.scheme != "acg-source") {
            dataSpec
        } else {
            val locator = SourceLocator.parse(dataSpec.uri.toString())
                ?: throw IOException("音乐源曲目标识无效，请重新搜索后播放")
            // Media3 invokes the resolver on its loader thread, including after queue restoration.
            check(Looper.myLooper() != Looper.getMainLooper())
            val requestId = requestIds.incrementAndGet()
            val playbackKey = dataSpec.key ?: locator.mediaId
            // A fresh attempt clears any previous preview/error for this identity. The sequence
            // lets the service ignore an older completion after a retry or duplicate occurrence.
            onResolved(SourceResolutionStatus(playbackKey, locator.mediaId, requestId, resolved = false))
            try {
                val resolved = runBlocking { repository.resolve(locator.sourceId, locator.trackId) }
                onResolved(SourceResolutionStatus(playbackKey, locator.mediaId, requestId,
                    resolved = true, preview = resolved.isPreview))
                dataSpec.withUri(Uri.parse(resolved.url))
            } catch (cancelled: CancellationException) {
                throw InterruptedIOException("播放请求已取消").apply { initCause(cancelled) }
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("播放请求已取消").apply { initCause(interrupted) }
            } catch (failure: SourceException) {
                val message = failure.message ?: "音乐源暂时无法播放该曲目"
                onResolved(SourceResolutionStatus(playbackKey, locator.mediaId, requestId,
                    resolved = true, error = message))
                throw SourceResolutionException(locator, playbackKey, requestId, failure)
            }
        }
    }
}
