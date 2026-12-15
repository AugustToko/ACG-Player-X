package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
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
    val sourceNotice: String? = null,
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
    val audioSessionId: Int? = null,
    val sleepTimer: SleepTimer = SleepTimer.Off,
    val sleepTimerRemainingMs: Long = 0L,
    val sleepTimerError: String? = null,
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
                    drainPendingActions(controller)
                }

                override fun onDisconnected(controller: MediaController) {
                    if (!closed) failConnection("播放服务连接已断开，请重新启动应用后重试")
                }
            })
            .buildAsync()

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private data class PendingAction(val mediaItemCount: Int, val action: (MediaController) -> Unit)
    // Appending a playlist must not replace an earlier request while the service connects.
    private val pendingActions = ArrayDeque<PendingAction>()
    private var pendingMediaItemCount = 0
    private var drainingPendingActions = false
    private var queueReadyTimeoutJob: Job? = null
    private var connectionFailure: String? = null
    var lastCommandError: String? = null
        private set
    private var closed = false
    private var timerRequestId = 0L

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
                        if (connectionFailure != null || !mediaController.isConnected) {
                            failConnection("播放服务连接已断开，请重新启动应用后重试")
                            MediaController.releaseFuture(controllerFuture)
                            return@onSuccess
                        }
                        controller = mediaController
                        mediaController.addListener(listener)
                        syncFrom(mediaController)
                        drainPendingActions(mediaController)
                    }
                    .onFailure {
                        failConnection("播放服务连接失败，请重新启动应用后重试")
                    }
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }

    fun play(
        song: Song,
        queue: List<Song>,
        startPositionMs: Long = 0L,
    ): Boolean {
        val snapshot = queue.toList()
        val startIndex = snapshot.indexOfFirst { it.id == song.id }
        if (startIndex < 0) return rejectCommand("当前列表已变化，请重新选择歌曲")
        return withController(mediaItemCount = snapshot.size) { player ->
            player.setMediaItems(snapshot.map(Song::toMediaItem), startIndex, startPositionMs.coerceAtLeast(0L))
            player.prepare()
            player.play()
        }
    }

    fun playMediaItems(items: List<MediaItem>, startIndex: Int = 0, ordered: Boolean = false): Boolean {
        if (items.isEmpty()) return rejectCommand("歌单没有可加入队列的曲目")
        val snapshot = items.toList()
        return withController(mediaItemCount = snapshot.size) { player ->
            if (ordered) {
                player.shuffleModeEnabled = false
                // Explicit whole-playlist playback must be able to leave its first song.
                if (player.repeatMode == Player.REPEAT_MODE_ONE) player.repeatMode = Player.REPEAT_MODE_OFF
            }
            player.setMediaItems(snapshot, startIndex.coerceIn(snapshot.indices), 0L)
            player.prepare()
            player.play()
        }
    }

    fun enqueueMediaItem(item: MediaItem, playNext: Boolean = false) {
        enqueueMediaItems(listOf(item), playNext)
    }

    /** One timeline mutation preserves order and duplicate occurrences within the supplied batch. */
    fun enqueueMediaItems(items: List<MediaItem>, playNext: Boolean = false): Boolean {
        if (items.isEmpty()) return rejectCommand("歌单没有可加入队列的曲目")
        val snapshot = items.toList()
        return withController(mediaItemCount = snapshot.size) { player ->
            if (player.mediaItemCount == 0) {
                player.setMediaItems(snapshot)
                player.prepare()
                player.play()
            } else {
                val index = if (playNext) {
                    (player.currentMediaItemIndex + 1).coerceIn(0, player.mediaItemCount)
                } else {
                    player.mediaItemCount
                }
                player.addMediaItems(index, snapshot)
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
        withController { it.togglePlayback() }
    }

    /** True means submitted. The service is authoritative for both the state and the deadline. */
    fun setSleepTimer(minutes: Int): Boolean {
        if (minutes !in SleepTimer.allowedMinutes) {
            timerRequestId++
            return rejectTimer("请输入 1 至 1440 的整数分钟数")
        }
        return sendTimerCommand(TIMER_COUNTDOWN, minutes)
    }

    fun stopAfterCurrentTrack(): Boolean = sendTimerCommand(TIMER_END_OF_TRACK)

    fun cancelSleepTimer(): Boolean = sendTimerCommand(TIMER_OFF)

    fun clearSleepTimerError() {
        _state.value = _state.value.copy(sleepTimerError = null)
    }

    private fun rejectTimer(message: String): Boolean {
        _state.value = _state.value.copy(sleepTimerError = message)
        return false
    }

    private fun sendTimerCommand(mode: String, minutes: Int? = null): Boolean {
        val requestId = ++timerRequestId
        val player = controller
        if (closed || connectionFailure != null || player == null || !isControllerReady(player)) {
            return rejectTimer("播放服务尚未就绪，请稍后重试")
        }
        if (!player.isSessionCommandAvailable(sleepTimerCommand)) {
            return rejectTimer("当前播放服务不支持睡眠定时")
        }
        val arguments = Bundle().apply {
            putString(TIMER_MODE, mode)
            minutes?.let { putInt(TIMER_MINUTES, it) }
        }
        clearSleepTimerError()
        val result = try {
            player.sendCustomCommand(sleepTimerCommand, arguments)
        } catch (_: RuntimeException) {
            return rejectTimer("无法发送定时请求，请稍后重试")
        }
        result.addListener(
            {
                if (requestId != timerRequestId || closed || controller !== player || connectionFailure != null) {
                    return@addListener
                }
                val code = try {
                    result.get().resultCode
                } catch (_: Exception) {
                    null
                }
                when (code) {
                    SessionResult.RESULT_SUCCESS -> Unit
                    SessionError.ERROR_INVALID_STATE -> rejectTimer("请先选择可播放的曲目，再设置定时")
                    SessionError.ERROR_BAD_VALUE -> rejectTimer("请输入 1 至 1440 的整数分钟数")
                    else -> rejectTimer("定时请求未完成，请稍后重试")
                }
            },
            ContextCompat.getMainExecutor(appContext),
        )
        return true
    }

    fun seekTo(positionMs: Long) {
        withController { player ->
            val duration = normalizedTime(player.duration)
            player.seekTo(positionMs.coerceIn(0L, duration.takeIf { it > 0L } ?: Long.MAX_VALUE))
        }
    }

    fun skipNext() {
        withController { it.skipForward() }
    }

    fun skipPrevious() {
        withController { it.skipBackward() }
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
        withController { it.clearMediaItems() }
    }

    override fun close() {
        if (closed) return
        closed = true
        progressJob.cancel()
        queueReadyTimeoutJob?.cancel()
        queueReadyTimeoutJob = null
        pendingActions.clear()
        pendingMediaItemCount = 0

        controller?.removeListener(listener)
        controller = null
        // Covers a completed future whose main-thread success listener has not run yet.
        MediaController.releaseFuture(controllerFuture)
    }

    private fun withController(mediaItemCount: Int = 0, action: (MediaController) -> Unit): Boolean {
        if (closed) return rejectCommand("播放连接已关闭，请重新启动应用后重试")
        connectionFailure?.let { return rejectCommand(it) }
        controller?.let { player ->
            if (isControllerReady(player) && !drainingPendingActions) {
                drainPendingActions(player)
                if (connectionFailure != null) return false
                return performControllerAction(player, action)
            }
            if (connectionFailure != null) return false
        }
        if (pendingActions.size >= MAX_PENDING_ACTIONS ||
            mediaItemCount > MAX_PENDING_MEDIA_ITEMS - pendingMediaItemCount
        ) return rejectCommand("播放服务仍在连接或恢复队列，待处理操作已达上限，请稍后重试")
        pendingActions.addLast(PendingAction(mediaItemCount, action))
        pendingMediaItemCount += mediaItemCount
        lastCommandError = null
        return true
    }

    private fun isControllerReady(player: MediaController): Boolean {
        if (!player.isConnected) return failConnection("播放服务连接已断开，请重新启动应用后重试")
        player.sessionExtras.getString(SESSION_QUEUE_RESTORE_ERROR)?.let { return failConnection(it) }
        return player.sessionExtras.getBoolean(SESSION_QUEUE_READY, false)
    }

    /** Handshake and extras callbacks share one bounded FIFO; a late ready signal cannot revive it. */
    private fun drainPendingActions(player: MediaController) {
        if (closed || connectionFailure != null || controller !== player || drainingPendingActions) return
        if (!isControllerReady(player)) {
            if (connectionFailure == null && queueReadyTimeoutJob == null) {
                queueReadyTimeoutJob = scope.launch {
                    delay(QUEUE_READY_TIMEOUT_MS)
                    if (!closed && connectionFailure == null && controller === player) {
                        if (isControllerReady(player)) {
                            drainPendingActions(player)
                        } else if (connectionFailure == null) {
                            failConnection("恢复播放队列超时，请重新启动应用后重试")
                        }
                    }
                }
            }
            return
        }

        queueReadyTimeoutJob?.cancel()
        queueReadyTimeoutJob = null
        drainingPendingActions = true
        try {
            while (pendingActions.isNotEmpty() && !closed && connectionFailure == null) {
                val pending = pendingActions.removeFirst()
                pendingMediaItemCount -= pending.mediaItemCount
                performControllerAction(player, pending.action)
            }
        } finally {
            drainingPendingActions = false
        }
    }

    private fun performControllerAction(player: MediaController, action: (MediaController) -> Unit): Boolean {
        if (!player.isConnected) return failConnection("播放服务连接已断开，请重新启动应用后重试")
        return try {
            action(player)
            if (!player.isConnected) {
                failConnection("播放服务连接已断开，请重新启动应用后重试")
            } else {
                lastCommandError = null
                true
            }
        } catch (_: Exception) {
            if (!player.isConnected) {
                failConnection("播放服务连接已断开，请重新启动应用后重试")
            } else {
                rejectCommand("播放服务暂时无法完成该操作，请检查播放器后重试")
            }
        }
    }

    private fun failConnection(message: String): Boolean {
        queueReadyTimeoutJob?.cancel()
        queueReadyTimeoutJob = null
        pendingActions.clear()
        pendingMediaItemCount = 0
        connectionFailure = message
        lastCommandError = message
        _state.value = _state.value.copy(
            isConnected = false, isPlaying = false, playWhenReady = false,
            isBuffering = false, errorMessage = message,
            audioSessionId = null, sleepTimer = SleepTimer.Off, sleepTimerRemainingMs = 0L,
        )
        return false
    }

    private fun rejectCommand(message: String): Boolean {
        lastCommandError = message
        _state.value = _state.value.copy(errorMessage = message)
        return false
    }

    private fun syncFrom(player: Player, rebuildQueue: Boolean = true) {
        if (closed || connectionFailure != null) return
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

        val extras = (player as? MediaController)?.sessionExtras
        val timer = extras?.currentSleepTimer() ?: SleepTimer.Off
        val sourceExtras = extras?.takeIf {
            it.getString(SESSION_SOURCE_MEDIA_ID) == currentItem?.mediaId &&
                it.getString(SESSION_SOURCE_PLAYBACK_KEY) == currentItem?.sourcePlaybackKey()
        }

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
                sourceNotice = sourceExtras?.getString(SESSION_SOURCE_NOTICE),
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
                audioSessionId = player.preparedAudioSessionId(),
                sleepTimer = timer,
                sleepTimerRemainingMs = timer.remainingMs(SystemClock.elapsedRealtime()),
                sleepTimerError = _state.value.sleepTimerError,
            )
    }

    private fun syncProgress(player: Player) {
        if (closed || connectionFailure != null) return
        val current = _state.value
        val position = normalizedTime(player.currentPosition)
        val duration = normalizedTime(player.duration)
        val buffered = normalizedTime(player.bufferedPosition)
        val remaining = current.sleepTimer.remainingMs(SystemClock.elapsedRealtime())

        if (
            remaining != current.sleepTimerRemainingMs ||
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
                    sleepTimerRemainingMs = remaining,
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
        const val MAX_PENDING_ACTIONS = 32
        const val MAX_PENDING_MEDIA_ITEMS = 20_000
        const val QUEUE_READY_TIMEOUT_MS = 30_000L
    }
}
