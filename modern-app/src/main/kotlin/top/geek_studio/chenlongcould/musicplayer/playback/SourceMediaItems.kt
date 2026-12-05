package top.geek_studio.chenlongcould.musicplayer.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI
import top.geek_studio.chenlongcould.musicplayer.sources.SourceLocator
import top.geek_studio.chenlongcould.musicplayer.sources.SourceTrack

internal const val SESSION_SOURCE_MEDIA_ID = "acg.source.mediaId"
internal const val SESSION_SOURCE_PLAYBACK_KEY = "acg.source.playbackKey"
internal const val SESSION_SOURCE_PREVIEW = "acg.source.preview"
internal const val SESSION_SOURCE_ERROR = "acg.source.error"
internal const val SESSION_SOURCE_NOTICE = "acg.source.notice"
internal const val SESSION_QUEUE_READY = "acg.queue.ready"
internal const val SESSION_QUEUE_RESTORE_ERROR = "acg.queue.restoreError"

/** Conversion completes before the UI commits its request; the controller only publishes the batch. */
class PreparedSourcePlaylistQueue internal constructor(internal val items: List<MediaItem>) {
    val size: Int get() = items.size
}

internal suspend fun prepareSourcePlaylistQueue(tracks: List<SourceTrack>): PreparedSourcePlaylistQueue =
    withContext(Dispatchers.Default) {
        val context = coroutineContext
        PreparedSourcePlaylistQueue(buildList(tracks.size) {
            for (track in tracks) {
                context.ensureActive()
                add(track.toMediaItem())
            }
        })
    }

/** Queue identity is durable; a signed streaming URL is resolved by the service on each open. */
fun SourceTrack.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(mediaId)
        .setUri(locator)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(artworkUrl?.let(Uri::parse))
                .setExtras(Bundle().apply { putString(MEDIA_EXTRA_CONTENT_URI, locator) })
                .build(),
        )
        .build()
        .withFreshSourcePlaybackKey()

/** An in-memory occurrence key separates duplicate queue entries without changing durable identity. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun MediaItem.withFreshSourcePlaybackKey(): MediaItem {
    val uri = localConfiguration?.uri?.toString() ?: return this
    if (SourceLocator.parse(uri) == null) return this
    val key = "acg-occurrence:${UUID.randomUUID()}"
    // Session timelines omit localConfiguration. Carry the same ephemeral key in metadata so a
    // controller can reject late status updates for another occurrence with the same mediaId.
    val extras = mediaMetadata.extras?.let(::Bundle) ?: Bundle()
    extras.putString(SESSION_SOURCE_PLAYBACK_KEY, key)
    return buildUpon()
        .setCustomCacheKey(key)
        .setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build())
        .build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun MediaItem.sourcePlaybackKey(): String =
    localConfiguration?.customCacheKey
        ?: mediaMetadata.extras?.getString(SESSION_SOURCE_PLAYBACK_KEY)
        ?: mediaId
