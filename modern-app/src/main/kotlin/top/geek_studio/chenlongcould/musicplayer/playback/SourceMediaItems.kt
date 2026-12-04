package top.geek_studio.chenlongcould.musicplayer.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI
import top.geek_studio.chenlongcould.musicplayer.sources.SourceTrack

internal const val SESSION_SOURCE_MEDIA_ID = "acg.source.mediaId"
internal const val SESSION_SOURCE_PREVIEW = "acg.source.preview"
internal const val SESSION_SOURCE_ERROR = "acg.source.error"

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
