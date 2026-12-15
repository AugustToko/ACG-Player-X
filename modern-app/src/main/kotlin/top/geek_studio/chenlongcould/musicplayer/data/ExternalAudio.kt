package top.geek_studio.chenlongcould.musicplayer.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Process
import android.provider.OpenableColumns
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.io.FileNotFoundException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI

internal const val MEDIA_EXTRA_TRANSIENT_AUDIO =
    "top.geek_studio.chenlongcould.musicplayer.extra.TRANSIENT_AUDIO"

internal data class ExternalAudioRequest(
    val uri: Uri?,
    val mimeType: String?,
    val readGrantOffered: Boolean,
) {
    companion object {
        fun from(intent: Intent?): ExternalAudioRequest? {
            if (intent?.action != Intent.ACTION_VIEW ||
                intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
            ) return null
            // Never retain an incoming Intent, its ClipData, or arbitrary parcelable extras.
            return ExternalAudioRequest(
                uri = intent.data,
                mimeType = intent.type,
                readGrantOffered = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
            )
        }
    }
}

internal sealed interface ExternalAudioResult {
    data class Ready(val item: MediaItem) : ExternalAudioResult
    data class Error(val message: String) : ExternalAudioResult
}

private const val NO_READ_ACCESS = "未获得此音频的读取授权，请从文件管理器重新打开"
private const val OPEN_TIMEOUT_MS = 12_000L

// A remote DocumentsProvider may ignore cancellation. Bound both running and waiting work so
// a broken provider cannot monopolize the shared IO dispatcher or stall a later VIEW request.
private val readers = ThreadPoolExecutor(
    2, 2, 20L, TimeUnit.SECONDS, ArrayBlockingQueue(2),
    { task -> Thread(task, "acg-open-audio").apply { isDaemon = true } },
).apply { allowCoreThreadTimeOut(true) }

internal suspend fun openExternalAudio(
    context: Context,
    request: ExternalAudioRequest,
): ExternalAudioResult {
    val uri = request.uri
    if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT ||
        uri.authority.isNullOrBlank() || uri.toString().length > 8_192
    ) return ExternalAudioResult.Error("无法识别音频地址，请从文件管理器打开音频文件")
    if (!request.readGrantOffered) return ExternalAudioResult.Error(NO_READ_ACCESS)

    val app = context.applicationContext
    return withTimeoutOrNull(OPEN_TIMEOUT_MS) {
        suspendCancellableCoroutine<ExternalAudioResult> { continuation ->
            val signal = CancellationSignal()
            val future = try {
                readers.submit {
                    if (!continuation.isActive) return@submit
                    val result = try {
                        readGrantedAudio(app, uri, request.mimeType, signal)
                    } catch (_: SecurityException) {
                        ExternalAudioResult.Error(NO_READ_ACCESS)
                    } catch (_: FileNotFoundException) {
                        ExternalAudioResult.Error("音频文件已移动、删除或暂时不可用")
                    } catch (_: Exception) {
                        ExternalAudioResult.Error("无法读取音频，请检查文件后重试")
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            } catch (_: RejectedExecutionException) {
                continuation.resume(ExternalAudioResult.Error("文件提供程序响应较慢，请稍后重试"))
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                future.cancel(true)
                readers.remove(future as Runnable)
                runCatching { signal.cancel() }
            }
        }
    } ?: ExternalAudioResult.Error("打开音频超时，请检查文件提供程序后重试")
}

private fun readGrantedAudio(
    context: Context,
    uri: Uri,
    mimeType: String?,
    signal: CancellationSignal,
): ExternalAudioResult {
    // An exported activity must not act as a proxy for its own broad library permissions.
    val granted = context.checkUriPermission(
        uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED
    if (!granted) return ExternalAudioResult.Error(NO_READ_ACCESS)

    val resolver = context.contentResolver
    if (!supportsExternalAudio(mimeType, resolver.getType(uri))) {
        return ExternalAudioResult.Error("此文件不是支持的音频，请选择单个音频文件")
    }
    signal.throwIfCanceled()
    val tags = resolver.openAssetFileDescriptor(uri, "r", signal)?.use { asset ->
        if (asset.length == 0L) return ExternalAudioResult.Error("音频文件为空")
        // Streaming providers may expose a pipe. Leave its contents to Media3.
        if (asset.length > 0L) asset.readAudioTags() else AudioTags()
    } ?: throw FileNotFoundException()

    signal.throwIfCanceled()
    val title = tags.title ?: resolver.displayName(uri, signal) ?: "外部音频"
    signal.throwIfCanceled()
    return ExternalAudioResult.Ready(externalAudioItem(uri, title, tags.artist, tags.album))
}

internal fun externalAudioItem(
    uri: Uri,
    title: String,
    artist: String?,
    album: String?,
): MediaItem {
    // Keep the URI in memory for embedded lyrics and artwork only. No persistable grant is
    // requested, and PlaybackStateStore omits this item even if an app offers one.
    val extras = Bundle().apply {
        putString(MEDIA_EXTRA_CONTENT_URI, uri.toString())
        putBoolean(MEDIA_EXTRA_TRANSIENT_AUDIO, true)
    }
    return MediaItem.Builder()
        .setMediaId(externalAudioId(uri.toString()).toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist ?: "未知艺术家")
                .setAlbumTitle(album ?: "未知专辑")
                .setExtras(extras)
                .build(),
        )
        .build()
}

private data class AudioTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
)

private fun AssetFileDescriptor.readAudioTags(): AudioTags {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(fileDescriptor, startOffset, length)
        AudioTags(
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).externalAudioText(),
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).externalAudioText()
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).externalAudioText(),
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).externalAudioText(),
        )
    } catch (_: RuntimeException) {
        // Some formats supported by ExoPlayer have no platform metadata extractor.
        AudioTags()
    } finally {
        runCatching { retriever.release() }
    }
}

private fun ContentResolver.displayName(uri: Uri, signal: CancellationSignal): String? =
    try {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column < 0 || !cursor.moveToFirst()) null
            else cursor.getString(column).externalAudioText()
        }
    } catch (denied: SecurityException) {
        throw denied
    } catch (_: Exception) {
        null
    }
