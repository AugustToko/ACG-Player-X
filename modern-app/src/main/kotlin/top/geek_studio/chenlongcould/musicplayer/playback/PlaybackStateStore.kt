package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import top.geek_studio.chenlongcould.musicplayer.data.MEDIA_EXTRA_TRANSIENT_AUDIO
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_FOLDER_PATH
import top.geek_studio.chenlongcould.musicplayer.sources.SourceLocator

data class PersistedQueueItem(
    val mediaId: String,
    val contentUri: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUri: String?,
    val folderPath: String?,
)

data class PlaybackQueueSnapshot(
    val items: List<PersistedQueueItem>,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleEnabled: Boolean,
    val playbackSpeed: Float = 1f,
)

data class PlaybackPositionSnapshot(
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleEnabled: Boolean,
    val playbackSpeed: Float = 1f,
)

data class RestoredPlaybackState(
    val mediaItems: List<MediaItem>,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleEnabled: Boolean,
    val playbackSpeed: Float = 1f,
)

class PlaybackStateStore(
    context: Context,
) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /**
     * Persists the complete queue synchronously. Callers must invoke this from a background
     * dispatcher so an OS force-stop immediately after the call cannot lose an acknowledged queue.
     */
    fun saveQueue(snapshot: PlaybackQueueSnapshot): Boolean {
        if (snapshot.items.isEmpty()) {
            return clear()
        }

        val items =
            JSONArray().apply {
                snapshot.items.forEach { item ->
                    // Reject a malformed snapshot before committing any of it. The captured index
                    // mapping must still match the exact set of persisted occurrences.
                    if (!isDurableEntry(item.mediaId, item.contentUri)) return false
                    put(
                        JSONObject()
                            .put(KEY_MEDIA_ID, item.mediaId)
                            .put(KEY_CONTENT_URI, item.contentUri)
                            .put(KEY_TITLE, item.title)
                            .put(KEY_ARTIST, item.artist)
                            .put(KEY_ALBUM, item.album)
                            .put(KEY_ARTWORK_URI, durableArtworkUri(item.contentUri, item.artworkUri)?.toString())
                            .put(KEY_FOLDER_PATH, item.folderPath.orEmpty()),
                    )
                }
            }

        return preferences.edit()
            .putString(KEY_QUEUE, items.toString())
            .putInt(KEY_CURRENT_INDEX, snapshot.currentIndex)
            .putLong(KEY_POSITION_MS, snapshot.positionMs)
            .putInt(KEY_REPEAT_MODE, snapshot.repeatMode)
            .putBoolean(KEY_SHUFFLE_ENABLED, snapshot.shuffleEnabled)
            .putFloat(KEY_PLAYBACK_SPEED, snapshot.playbackSpeed)
            .commit()
    }

    /** Persists position and playback modes durably. Invoke from a background dispatcher. */
    fun savePosition(snapshot: PlaybackPositionSnapshot): Boolean {
        if (!preferences.contains(KEY_QUEUE)) return false

        return preferences.edit()
            .putInt(KEY_CURRENT_INDEX, snapshot.currentIndex)
            .putLong(KEY_POSITION_MS, snapshot.positionMs)
            .putInt(KEY_REPEAT_MODE, snapshot.repeatMode)
            .putBoolean(KEY_SHUFFLE_ENABLED, snapshot.shuffleEnabled)
            .putFloat(KEY_PLAYBACK_SPEED, snapshot.playbackSpeed)
            .commit()
    }

    fun restore(): RestoredPlaybackState? {
        // Read one consistent snapshot. A corrupt optional preference should lose only that
        // field, rather than disabling all controls on every subsequent service connection.
        val saved = preferences.all
        val rawQueue = saved[KEY_QUEUE] ?: return null
        val array = try {
            (rawQueue as? String)?.let { JSONArray(it) }
        } catch (_: JSONException) {
            null
        }
        if (array == null || array.length() == 0) {
            clear()
            return null
        }

        val selected = saved[KEY_CURRENT_INDEX] as? Int ?: 0
        var currentIndex = -1
        var selectedSurvived = false
        val mediaItems = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val mediaId = item.optString(KEY_MEDIA_ID)
                val contentUri = item.optString(KEY_CONTENT_URI)
                if (!isDurableEntry(mediaId, contentUri)) continue

                // A missing row before the current song must not change which occurrence resumes.
                // If the selected row itself is gone, start the next surviving one from zero.
                if (currentIndex < 0 && index >= selected) {
                    currentIndex = size
                    selectedSurvived = index == selected
                }
                val folderPath = item.optString(KEY_FOLDER_PATH).takeIf(String::isNotBlank)
                val extras = Bundle().apply {
                    putString(MEDIA_EXTRA_CONTENT_URI, contentUri)
                    folderPath?.let { putString(MEDIA_EXTRA_FOLDER_PATH, it) }
                }
                val metadata = MediaMetadata.Builder()
                    .setTitle(item.optString(KEY_TITLE))
                    .setArtist(item.optString(KEY_ARTIST))
                    .setAlbumTitle(item.optString(KEY_ALBUM))
                    .setArtworkUri(durableArtworkUri(contentUri, item.optString(KEY_ARTWORK_URI)))
                    .setExtras(extras)
                    .build()

                add(
                    MediaItem.Builder()
                        .setMediaId(mediaId)
                        .setUri(Uri.parse(contentUri))
                        .setMediaMetadata(metadata)
                        .build()
                        .withFreshSourcePlaybackKey(),
                )
            }
        }
        if (mediaItems.isEmpty()) {
            clear()
            return null
        }

        val repeatMode = when (saved[KEY_REPEAT_MODE]) {
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
        return RestoredPlaybackState(
            mediaItems = mediaItems,
            currentIndex = currentIndex.takeIf { it >= 0 } ?: mediaItems.lastIndex,
            positionMs = (saved[KEY_POSITION_MS] as? Long)?.takeIf { selectedSurvived && it >= 0L } ?: 0L,
            repeatMode = repeatMode,
            shuffleEnabled = saved[KEY_SHUFFLE_ENABLED] as? Boolean ?: false,
            playbackSpeed = (saved[KEY_PLAYBACK_SPEED] as? Float)
                ?.takeIf { it.isFinite() && it in 0.5f..2f } ?: 1f,
        )
    }

    private fun isDurableEntry(mediaId: String, contentUri: String): Boolean {
        if (mediaId.isBlank()) return false
        val uri = Uri.parse(contentUri)
        return when (uri.scheme) {
            SourceLocator.SCHEME -> SourceLocator.parse(contentUri)?.mediaId == mediaId
            ContentResolver.SCHEME_CONTENT, ContentResolver.SCHEME_ANDROID_RESOURCE ->
                !uri.authority.isNullOrEmpty() && !mediaId.startsWith("source:")
            ContentResolver.SCHEME_FILE -> !uri.path.isNullOrBlank() && !mediaId.startsWith("source:")
            else -> false
        }
    }

    fun clear(): Boolean = preferences.edit().clear().commit()

    private fun durableArtworkUri(contentUri: String, artworkUri: String?): Uri? {
        val artwork = artworkUri?.takeIf(String::isNotBlank)?.let(Uri::parse) ?: return null
        if (!contentUri.startsWith("${SourceLocator.SCHEME}:", ignoreCase = true)) return artwork
        return when (artwork.scheme) {
            ContentResolver.SCHEME_CONTENT, ContentResolver.SCHEME_FILE, ContentResolver.SCHEME_ANDROID_RESOURCE -> artwork
            else -> null
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "playback_restore_state"
        const val KEY_QUEUE = "queue"
        const val KEY_CURRENT_INDEX = "current_index"
        const val KEY_POSITION_MS = "position_ms"
        const val KEY_REPEAT_MODE = "repeat_mode"
        const val KEY_SHUFFLE_ENABLED = "shuffle_enabled"
        const val KEY_PLAYBACK_SPEED = "playback_speed"

        const val KEY_MEDIA_ID = "media_id"
        const val KEY_CONTENT_URI = "content_uri"
        const val KEY_TITLE = "title"
        const val KEY_ARTIST = "artist"
        const val KEY_ALBUM = "album"
        const val KEY_ARTWORK_URI = "artwork_uri"
        const val KEY_FOLDER_PATH = "folder_path"
    }
}

internal class PersistedQueuePositions(
    private val timeline: Timeline,
    private val indices: IntArray,
) {
    fun capture(player: Player): PlaybackPositionSnapshot? {
        val current = player.currentMediaItemIndex
        val index = indices.getOrNull(current) ?: return null
        if (index < 0) return null
        // Source refreshes replace Timeline objects without changing the queue. Verify the
        // occurrence at this index so a later position update still works, even for duplicates.
        val latest = player.currentTimeline
        if (latest !== timeline && (latest.windowCount != indices.size ||
            latest.getWindow(current, Timeline.Window()).uid != timeline.getWindow(current, Timeline.Window()).uid)
        ) return null
        return PlaybackPositionSnapshot(
            currentIndex = index,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            repeatMode = player.repeatMode,
            shuffleEnabled = player.shuffleModeEnabled,
            playbackSpeed = player.playbackParameters.speed,
        )
    }
}

internal class CapturedPlaybackQueue(
    val snapshot: PlaybackQueueSnapshot,
    val positions: PersistedQueuePositions,
)

internal fun Player.captureQueueSnapshot(): CapturedPlaybackQueue {
    val indices = IntArray(mediaItemCount) { -1 }
    val positions = PersistedQueuePositions(currentTimeline, indices)
    val items =
        buildList {
            for (index in 0 until mediaItemCount) {
                val item = getMediaItemAt(index)
                val metadata = item.mediaMetadata
                if (metadata.extras?.getBoolean(MEDIA_EXTRA_TRANSIENT_AUDIO) == true) continue
                val contentUri =
                    metadata.extras
                        ?.getString(MEDIA_EXTRA_CONTENT_URI)
                        ?.takeIf(String::isNotBlank)
                        ?: continue

                indices[index] = size
                add(
                    PersistedQueueItem(
                        mediaId = item.mediaId,
                        contentUri = contentUri,
                        title = metadata.title?.toString().orEmpty(),
                        artist = metadata.artist?.toString().orEmpty(),
                        album = metadata.albumTitle?.toString().orEmpty(),
                        artworkUri = metadata.artworkUri?.toString(),
                        folderPath = metadata.extras?.getString(MEDIA_EXTRA_FOLDER_PATH),
                    ),
                )
            }
        }
    val position = positions.capture(this)
    val snapshot = PlaybackQueueSnapshot(
        items = items,
        currentIndex = position?.currentIndex ?: 0,
        positionMs = position?.positionMs ?: 0L,
        repeatMode = repeatMode,
        shuffleEnabled = shuffleModeEnabled,
        playbackSpeed = playbackParameters.speed,
    )
    return CapturedPlaybackQueue(snapshot, positions)
}
