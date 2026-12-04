package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI
import top.geek_studio.chenlongcould.musicplayer.model.Song
import top.geek_studio.chenlongcould.musicplayer.model.toMediaItem

data class QueueItemUi(
    val mediaId: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUri: Uri?,
    val mediaUri: Uri?,
)

data class PlaybackUiState(
    val isConnected: Boolean = false,
    val mediaId: String? = null,
    val mediaUri: Uri? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artworkUri: Uri? = null,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val isBuffering: Boolean = false,
    val isEnded: Boolean = false,
    val errorMessage: String? = null,
    val isPreview: Boolean = false,
    val playbackSpeed: Float = 1f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val currentIndex: Int = C.INDEX_UNSET,
    val queueSize: Int = 0,
    val queue: List<QueueItemUi> = emptyList(),
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
)

class PlayerConnection(
    context: Context,
    private val scope: CoroutineScope,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val sessionToken =
        SessionToken(
            appContext,
            ComponentName(appContext, PlaybackService::class.java),
        )
    private val controllerFuture =
        MediaController.Builder(appContext, sessionToken)
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    syncFrom(controller, rebuildQueue = false)
                }
            })
            .buildAsync()

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var pendingAction: ((MediaController) -> Unit)? = null
    private var closed = false

    private val listener =
        object : Player.Listener {
            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                syncFrom(player, rebuildQueue = events.contains(Player.EVENT_TIMELINE_CHANGED))
            }
        }

    private val progressJob: Job =
        scope.launch {
            while (isActive) {
                controller?.let(::syncProgress)
                delay(if (_state.value.isPlaying) 500L else 1_000L)
            }
        }

    init {
        controllerFuture.addListener(
            {
                if (closed) return@addListener

                runCatching { controllerFuture.get() }
                    .onSuccess { mediaController ->
                        controller = mediaController
                        mediaController.addListener(listener)
                        syncFrom(mediaController)
                        pendingAction?.invoke(mediaController)
                        pendingAction = null
                    }
                    .onFailure {
                        _state.value = PlaybackUiState(isConnected = false)
                    }
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }

    fun play(
        song: Song,
        queue: List<Song>,
    ) {
        withController { player ->
            val mediaItems = queue.map(Song::toMediaItem)
            val startIndex = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)

            player.setMediaItems(mediaItems, startIndex, 0L)
            player.prepare()
            player.play()
        }
    }

    fun playMediaItems(items: List<MediaItem>, startIndex: Int = 0) {
        if (items.isEmpty()) return
        withController { player ->
            player.setMediaItems(items, startIndex.coerceIn(items.indices), 0L)
            player.prepare()
            player.play()
        }
    }

    fun enqueueMediaItem(item: MediaItem, playNext: Boolean = false) {
        withController { player ->
            if (player.mediaItemCount == 0) {
                player.setMediaItem(item)
                player.prepare()
                player.play()
            } else {
                val index = if (playNext) {
                    (player.currentMediaItemIndex + 1).coerceIn(0, player.mediaItemCount)
                } else {
                    player.mediaItemCount
                }
                player.addMediaItem(index, item)
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        if (!speed.isFinite()) return
        withController { it.setPlaybackSpeed(speed.coerceIn(0.5f, 2f)) }
    }

    fun retryPlayback() {
        withController { player ->
            if (player.mediaItemCount > 0) {
                player.prepare()
                player.play()
            }
        }
    }

    fun togglePlayPause() {
        withController { player ->
            if (player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null) {
                player.pause()
            } else if (player.mediaItemCount > 0) {
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                if (player.playbackState == Player.STATE_IDLE || player.playerError != null) player.prepare()
                player.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        withController { player ->
            val duration = normalizedTime(player.duration)
            player.seekTo(positionMs.coerceIn(0L, duration.takeIf { it > 0L } ?: Long.MAX_VALUE))
        }
    }

    fun skipNext() {
        withController { player ->
            val needsPrepare = player.playerError != null
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
            } else {
                player.seekTo(0L)
            }
            if (needsPrepare) player.prepare()
        }
    }

    fun skipPrevious() {
        withController { player ->
            val needsPrepare = player.playerError != null
            if (player.currentPosition > RESTART_THRESHOLD_MS || !player.hasPreviousMediaItem()) {
                player.seekTo(0L)
            } else {
                player.seekToPreviousMediaItem()
            }
            if (needsPrepare) player.prepare()
        }
    }

    fun toggleShuffle() {
        withController { player ->
            player.shuffleModeEnabled = !player.shuffleModeEnabled
        }
    }

    fun cycleRepeatMode() {
        withController { player ->
            player.repeatMode =
                when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
        }
    }

    fun jumpToQueueItem(index: Int) {
        withController { player ->
            if (index in 0 until player.mediaItemCount) {
                player.seekToDefaultPosition(index)
                if (player.playbackState == Player.STATE_IDLE || player.playerError != null) player.prepare()
                player.play()
            }
        }
    }

    fun moveQueueItem(
        fromIndex: Int,
        toIndex: Int,
    ) {
        withController { player ->
            if (
                fromIndex in 0 until player.mediaItemCount &&
                toIndex in 0 until player.mediaItemCount &&
                fromIndex != toIndex
            ) {
                player.moveMediaItem(fromIndex, toIndex)
            }
        }
    }

    fun removeQueueItem(index: Int) {
        withController { player ->
            if (index in 0 until player.mediaItemCount) {
                player.removeMediaItem(index)
            }
        }
    }

    fun clearQueue() {
        withController(MediaController::clearMediaItems)
    }

    override fun close() {
        closed = true
        progressJob.cancel()
        pendingAction = null

        controller?.run {
            removeListener(listener)
            release()
        }
        controller = null
        controllerFuture.cancel(true)
    }

    private fun withController(action: (MediaController) -> Unit) {
        controller?.let(action) ?: run {
            pendingAction = action
        }
    }

    private fun syncFrom(player: Player, rebuildQueue: Boolean = true) {
        val currentItem = player.currentMediaItem
        val metadata = player.mediaMetadata
        val queueItems = if (!rebuildQueue && _state.value.queue.size == player.mediaItemCount) {
            _state.value.queue
        } else {
            buildList {
                for (index in 0 until player.mediaItemCount) {
                    val item = player.getMediaItemAt(index)
                    val itemMetadata = item.mediaMetadata
                    val contentUri =
                        itemMetadata.extras
                            ?.getString(MEDIA_EXTRA_CONTENT_URI)
                            ?.takeIf(String::isNotBlank)
                            ?.let(Uri::parse)

                    add(
                        QueueItemUi(
                            mediaId = item.mediaId,
                            title = itemMetadata.title?.toString().orEmpty(),
                            artist = itemMetadata.artist?.toString().orEmpty(),
                            album = itemMetadata.albumTitle?.toString().orEmpty(),
                            artworkUri = itemMetadata.artworkUri,
                            mediaUri = contentUri,
                        ),
                    )
                }
            }
        }
        val currentIndex =
            player.currentMediaItemIndex
                .takeIf { it in queueItems.indices }
                ?: C.INDEX_UNSET
        val mediaUri =
            metadata.extras
                ?.getString(MEDIA_EXTRA_CONTENT_URI)
                ?.takeIf(String::isNotBlank)
                ?.let(Uri::parse)
                ?: queueItems.getOrNull(currentIndex)?.mediaUri

        val sourceExtras = (player as? MediaController)?.sessionExtras
            ?.takeIf { it.getString(SESSION_SOURCE_MEDIA_ID) == currentItem?.mediaId }

        _state.value =
            PlaybackUiState(
                isConnected = true,
                mediaId = currentItem?.mediaId,
                mediaUri = mediaUri,
                title = metadata.title?.toString().orEmpty(),
                artist = metadata.artist?.toString().orEmpty(),
                album = metadata.albumTitle?.toString().orEmpty(),
                artworkUri = metadata.artworkUri,
                isPlaying = player.isPlaying,
                playWhenReady = player.playWhenReady,
                isBuffering = player.playbackState == Player.STATE_BUFFERING,
                isEnded = player.playbackState == Player.STATE_ENDED,
                errorMessage = player.playerError?.let { error ->
                    sourceExtras?.getString(SESSION_SOURCE_ERROR) ?: playbackErrorMessage(error)
                },
                isPreview = sourceExtras?.getBoolean(SESSION_SOURCE_PREVIEW) == true,
                playbackSpeed = player.playbackParameters.speed,
                positionMs = normalizedTime(player.currentPosition),
                durationMs = normalizedTime(player.duration),
                bufferedPositionMs = normalizedTime(player.bufferedPosition),
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = player.repeatMode,
                currentIndex = currentIndex,
                queueSize = queueItems.size,
                queue = queueItems,
                hasNext = player.hasNextMediaItem(),
                hasPrevious = player.hasPreviousMediaItem(),
            )
    }

    private fun syncProgress(player: Player) {
        val current = _state.value
        val position = normalizedTime(player.currentPosition)
        val duration = normalizedTime(player.duration)
        val buffered = normalizedTime(player.bufferedPosition)

        if (
            position != current.positionMs ||
                duration != current.durationMs ||
                buffered != current.bufferedPositionMs ||
                player.isPlaying != current.isPlaying
        ) {
            _state.value =
                current.copy(
                    isPlaying = player.isPlaying,
                    positionMs = position,
                    durationMs = duration,
                    bufferedPositionMs = buffered,
                )
        }
    }

    private fun normalizedTime(value: Long): Long =
        value
            .takeUnless { it == C.TIME_UNSET || it < 0L }
            ?: 0L

    private fun playbackErrorMessage(error: PlaybackException): String =
        when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接失败，请检查网络后重试"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "音频地址失效或服务拒绝访问，请重试以刷新地址"
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "音频文件不可用，请检查文件或音乐源"
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "没有读取音频的权限"
            else -> "暂时无法播放该曲目，请重试或切换歌曲"
        }

    private companion object {
        const val RESTART_THRESHOLD_MS = 3_000L
    }
}
