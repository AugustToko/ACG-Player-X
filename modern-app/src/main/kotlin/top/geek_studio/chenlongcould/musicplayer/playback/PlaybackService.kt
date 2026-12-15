package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.glance.appwidget.updateAll
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import top.geek_studio.chenlongcould.musicplayer.data.LibraryStateRepository
import top.geek_studio.chenlongcould.musicplayer.sources.SourceErrorKind
import top.geek_studio.chenlongcould.musicplayer.sources.SourceLocator
import top.geek_studio.chenlongcould.musicplayer.sources.SourceRepository
import top.geek_studio.chenlongcould.musicplayer.widget.PlaybackWidget
import top.geek_studio.chenlongcould.musicplayer.widget.PlaybackWidgetStateStore
import top.geek_studio.chenlongcould.musicplayer.widget.toPlaybackWidgetState

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val serviceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val analyticsMutex = Mutex()
    private val playbackAnalyticsSampler = PlaybackAnalyticsSampler()

    private lateinit var player: ExoPlayer
    private lateinit var sleepTimerSession: SleepTimerSession
    private lateinit var effectSession: AudioEffectSession
    private lateinit var playbackStateStore: PlaybackStateStore
    private lateinit var playbackWidgetStateStore: PlaybackWidgetStateStore
    private lateinit var libraryStateRepository: LibraryStateRepository
    private var mediaSession: MediaSession? = null
    private var committedPositions: PersistedQueuePositions? = null
    private var queueSaveJob: Job? = null
    private var queueDirty = false
    private var saveWarning: String? = null
    private var positionSaveJob: Job? = null
    private var widgetUpdateJob: Job? = null
    private var analyticsLoopJob: Job? = null
    private val sourceStatuses = object : LinkedHashMap<String, SourceResolutionStatus>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SourceResolutionStatus>?): Boolean =
            size > 64
    }
    private var queueGeneration = 0L
    private var queueRestoreComplete = false
    private var queueRestoreError: String? = null
    private var unavailableSkipJob: Job? = null
    private val unavailableWindowUids = HashSet<Any>()
    private var automaticSkipTargetUid: Any? = null
    private var skippedUnavailableCount = 0
    private var sourceQueueNotice: String? = null
    private var lastPlayWhenReady = false

    private val playerListener =
        object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    queueGeneration++
                    // Source updates (duration, buffering, etc.) should not serialize a 10k queue.
                    persistQueue()
                    resetUnavailableRecovery()
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK) return
                if (automaticSkipTargetUid != null && newPosition.windowUid == automaticSkipTargetUid) {
                    automaticSkipTargetUid = null
                } else {
                    // A manual seek/retry starts a new attempt rather than inheriting a failed pass.
                    resetUnavailableRecovery()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    sleepTimerSession.handle(TimerEvent.TRACK_ENDED)
                } else if (playWhenReady) {
                    sleepTimerSession.handle(TimerEvent.CLOCK)
                }
                val resumed = playWhenReady && !lastPlayWhenReady
                lastPlayWhenReady = playWhenReady
                if (resumed) {
                    resetUnavailableRecovery()
                } else if (!playWhenReady) {
                    unavailableSkipJob?.cancel()
                    automaticSkipTargetUid = null
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Bound a consecutive failure pass, while allowing later deliberate repeat cycles.
                if (isPlaying) unavailableWindowUids.clear()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!sleepTimerSession.handle(TimerEvent.PLAYBACK_FAILED)) skipUnavailableSource(error)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && player.currentMediaItem != null) {
                    sleepTimerSession.handle(TimerEvent.TRACK_ENDED)
                }
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                val transition = when {
                    mediaItem == null -> TimerEvent.QUEUE_CLEARED
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> TimerEvent.TRACK_ENDED
                    else -> TimerEvent.TRACK_CHANGED
                }
                sleepTimerSession.handle(transition)
                val online = mediaItem?.localConfiguration?.uri?.scheme == SourceLocator.SCHEME
                player.setWakeMode(if (online) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
                publishSessionState()
                playbackAnalyticsSampler.onMediaItemTransition()
                requestPlaybackAnalyticsSample()
            }

            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                if (
                    events.contains(Player.EVENT_AUDIO_SESSION_ID) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
                ) {
                    effectSession.update(player.preparedAudioSessionId())
                }
                if (
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                    events.contains(Player.EVENT_REPEAT_MODE_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED) ||
                    events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) ||
                    events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
                    events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                ) {
                    persistPosition()
                }
                if (
                    events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_MEDIA_METADATA_CHANGED) ||
                    events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
                    events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    events.contains(Player.EVENT_PLAYER_ERROR) ||
                    events.contains(Player.EVENT_REPEAT_MODE_CHANGED) ||
                    events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
                ) {
                    publishWidgetState()
                }
                if (
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                    events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
                ) {
                    requestPlaybackAnalyticsSample()
                }
            }
        }

    override fun onCreate() {
        super.onCreate()

        effectSession = AudioEffectSession(this)
        playbackStateStore = PlaybackStateStore(this)
        playbackWidgetStateStore = PlaybackWidgetStateStore(this)
        libraryStateRepository = LibraryStateRepository(this)
        val audioAttributes =
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build()

        player =
            ExoPlayer.Builder(this)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        sourceMediaDataSourceFactory(this, SourceRepository(this)) { status ->
                            serviceScope.launch {
                                val previous = sourceStatuses[status.playbackKey]
                                if (!status.supersedes(previous)) return@launch
                                sourceStatuses[status.playbackKey] = status
                                if (status.playbackKey == player.currentMediaItem?.sourcePlaybackKey()) {
                                    publishSessionState()
                                }
                            }
                        },
                    ),
                )
                .build()
                .apply {
                    setAudioAttributes(audioAttributes, true)
                    setHandleAudioBecomingNoisy(true)
                }

        sleepTimerSession = SleepTimerSession(
            packageName = packageName,
            player = player,
            scope = serviceScope,
            ready = { queueRestoreComplete && queueRestoreError == null },
            publish = ::publishSessionState,
        )
        player.addListener(playerListener)
        mediaSession =
            MediaSession.Builder(this, player)
                .setCallback(sleepTimerSession)
                .build()

        // A controller may connect while restore is reading preferences. Publish the barrier
        // before exposing the session so append commands cannot mistake that state for no queue.
        publishSessionState()
        restorePlaybackState()
        startPeriodicPositionPersistence()
        startPeriodicPlaybackAnalytics()
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        flushPlaybackState()
        requestPlaybackAnalyticsSample()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        unavailableSkipJob?.cancel()
        queueSaveJob?.cancel()
        positionSaveJob?.cancel()
        widgetUpdateJob?.cancel()
        analyticsLoopJob?.cancel()
        playbackAnalyticsSampler.finish(capturePlaybackSample())?.let { batch ->
            val repository = libraryStateRepository
            val mutex = analyticsMutex
            lifecycleWrites.launch { mutex.withLock { writePlaybackBatch(repository, batch) } }
        }
        flushPlaybackState()
        if (queueRestoreComplete || queueGeneration > 0) {
            val widget = player.toPlaybackWidgetState().copy(isPlaying = false)
            val widgetStore = playbackWidgetStateStore
            lifecycleWrites.launch { widgetStore.write(widget) }
        }
        player.removeListener(playerListener)
        sleepTimerSession.release()
        effectSession.update(null)
        mediaSession?.release()
        mediaSession = null
        player.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun restorePlaybackState() {
        val generation = queueGeneration
        serviceScope.launch {
            try {
                val restored =
                    withContext(persistenceDispatcher) {
                        playbackStateStore.restore()
                    } ?: return@launch

                // An import/append followed by a clear is still a user decision. A slow restore
                // must not repopulate that now-empty queue with an older snapshot.
                if (queueGeneration != generation || player.mediaItemCount != 0) return@launch

                player.repeatMode = restored.repeatMode
                player.setPlaybackSpeed(restored.playbackSpeed)
                player.shuffleModeEnabled = restored.shuffleEnabled
                player.setMediaItems(
                    restored.mediaItems,
                    restored.currentIndex,
                    restored.positionMs,
                )
                player.pause()
                player.prepare()
                requestPlaybackAnalyticsSample()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                queueRestoreError = "上次播放队列恢复失败，请重新启动应用后重试"
            } finally {
                if (isActive) {
                    // Media3 batches PlayerInfo on the application looper. Let its already-queued
                    // timeline notification precede readiness, including for an empty snapshot.
                    yield()
                    queueRestoreComplete = true
                    publishSessionState()
                    publishWidgetState()
                }
            }
        }
    }

    private fun persistQueue() {
        queueDirty = true
        committedPositions = null
        positionSaveJob?.cancel()
        queueSaveJob?.cancel()
        queueSaveJob =
            serviceScope.launch {
                delay(QUEUE_SAVE_DEBOUNCE_MS)
                // Capture after the debounce so rapid repeat/shuffle changes cannot be overwritten
                // by the stale state that existed when the timeline event first arrived.
                val captured = player.captureQueueSnapshot()
                val queuePersisted =
                    withContext(persistenceDispatcher) {
                        playbackStateStore.saveQueue(captured.snapshot)
                    }
                // Capture once more after the durable queue write. This closes the small window in
                // which playback modes can change while SharedPreferences is committing the queue.
                reportSaveResult(queuePersisted)
                if (queuePersisted) {
                    queueDirty = false
                    committedPositions = captured.positions
                    persistPosition()
                }
            }
    }

    private fun persistPosition() {
        val snapshot = committedPositions?.capture(player) ?: return
        positionSaveJob?.cancel()
        positionSaveJob = serviceScope.launch {
            reportSaveResult(withContext(persistenceDispatcher) { playbackStateStore.savePosition(snapshot) })
        }
    }

    private fun reportSaveResult(saved: Boolean) {
        val warning = if (saved) null else "播放进度暂时无法保存，请检查可用存储空间"
        if (warning != saveWarning) {
            saveWarning = warning
            publishSessionState()
        }
    }

    /** A task swipe or unbind may happen within the queue debounce, including after a clear. */
    private fun flushPlaybackState() {
        val store = playbackStateStore
        if (queueDirty) {
            val queue = player.captureQueueSnapshot().snapshot
            lifecycleWrites.launch { store.saveQueue(queue) }
        } else {
            // Also protects the old queue when this service is destroyed during a cold restore.
            val position = committedPositions?.capture(player) ?: return
            lifecycleWrites.launch { store.savePosition(position) }
        }
    }

    private fun publishWidgetState() {
        if (!queueRestoreComplete && queueGeneration == 0L) return
        val snapshot = player.toPlaybackWidgetState()
        widgetUpdateJob?.cancel()
        widgetUpdateJob =
            serviceScope.launch {
                delay(WIDGET_UPDATE_DEBOUNCE_MS)
                withContext(persistenceDispatcher) {
                    playbackWidgetStateStore.write(snapshot)
                }
                PlaybackWidget().updateAll(this@PlaybackService)
            }
    }

    private fun publishSessionState() {
        val item = player.currentMediaItem
        val mediaId = item?.mediaId
        val status = item?.sourcePlaybackKey()?.let(sourceStatuses::get)
        mediaSession?.setSessionExtras(Bundle().apply {
            putBoolean(SESSION_QUEUE_READY, queueRestoreComplete)
            putString(SESSION_QUEUE_RESTORE_ERROR, queueRestoreError)
            putString(SESSION_SOURCE_MEDIA_ID, mediaId)
            putString(SESSION_SOURCE_PLAYBACK_KEY, item?.sourcePlaybackKey())
            putBoolean(SESSION_SOURCE_PREVIEW, status?.preview == true)
            putString(SESSION_SOURCE_ERROR, status?.error)
            putString(SESSION_SOURCE_NOTICE, sourceQueueNotice ?: saveWarning)
            putSleepTimer(sleepTimerSession.timer)
        })
    }

    private fun resetUnavailableRecovery() {
        unavailableSkipJob?.cancel()
        automaticSkipTargetUid = null
        unavailableWindowUids.clear()
        skippedUnavailableCount = 0
        sourceQueueNotice = null
        publishSessionState()
    }

    /** Only a provider's explicit unavailability is skippable; transport/configuration failures stop. */
    private fun skipUnavailableSource(error: PlaybackException) {
        val failure = sourceResolutionFailure(error) ?: return
        if (failure.failure.kind != SourceErrorKind.UNAVAILABLE || !player.playWhenReady) return
        val mediaItem = player.currentMediaItem ?: return
        val locator = mediaItem.localConfiguration?.uri?.toString()?.let(SourceLocator::parse) ?: return
        if (failure.locator != locator || mediaItem.mediaId != locator.mediaId) return
        if (failure.playbackKey != mediaItem.sourcePlaybackKey()) return
        if ((sourceStatuses[failure.playbackKey]?.requestId ?: 0L) > failure.requestId) return

        val timeline = player.currentTimeline
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex !in 0 until timeline.windowCount) return
        // A prebuffered later period can also fail. Do not advance the current song for that error,
        // or use a track ID to confuse two occurrences of the same song in the queue.
        val periodId = (error as? ExoPlaybackException)?.mediaPeriodId ?: return
        val periodIndex = timeline.getIndexOfPeriod(periodId.periodUid)
        if (periodIndex == C.INDEX_UNSET ||
            timeline.getPeriod(periodIndex, Timeline.Period()).windowIndex != currentIndex
        ) return
        val failedUid = timeline.getWindow(currentIndex, Timeline.Window()).uid
        val generation = queueGeneration
        unavailableSkipJob?.cancel()
        unavailableSkipJob = serviceScope.launch {
            // Let the error event finish, then reject an intervening pause, seek, retry or new queue.
            yield()
            if (generation != queueGeneration || player.playerError !== error || !player.playWhenReady ||
                player.currentMediaItemIndex != currentIndex ||
                currentIndex !in 0 until player.currentTimeline.windowCount ||
                (sourceStatuses[failure.playbackKey]?.requestId ?: 0L) > failure.requestId ||
                player.currentTimeline.getWindow(currentIndex, Timeline.Window()).uid != failedUid
            ) return@launch

            unavailableWindowUids.add(failedUid)
            sourceStatuses[failure.playbackKey] = SourceResolutionStatus(
                failure.playbackKey, locator.mediaId, failure.requestId,
                resolved = true, error = failure.failure.message ?: "歌曲暂时不可播放",
            )
            val nextIndex = nextUntriedWindow(currentIndex)
            if (nextIndex == C.INDEX_UNSET) {
                sourceQueueNotice = "没有可继续尝试的后续曲目，已停止自动切换；可重试或手动选歌"
                automaticSkipTargetUid = null
                player.pause()
                publishSessionState()
                return@launch
            }

            skippedUnavailableCount = (skippedUnavailableCount + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val title = mediaItem.mediaMetadata.title?.toString().orEmpty().take(80).ifBlank { "当前曲目" }
            sourceQueueNotice = "已跳过 $skippedUnavailableCount 首不可播放曲目（最近：$title）"
            automaticSkipTargetUid = player.currentTimeline.getWindow(nextIndex, Timeline.Window()).uid
            publishSessionState()
            player.seekToDefaultPosition(nextIndex)
            player.prepare()
            // Keep playWhenReady unchanged. A restored/paused queue never starts itself here.
        }
    }

    private fun nextUntriedWindow(currentIndex: Int): Int {
        val timeline = player.currentTimeline
        val repeatMode = if (player.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else player.repeatMode
        var candidate = timeline.getNextWindowIndex(currentIndex, repeatMode, player.shuffleModeEnabled)
        val window = Timeline.Window()
        repeat(timeline.windowCount) {
            if (candidate == C.INDEX_UNSET) return C.INDEX_UNSET
            if (timeline.getWindow(candidate, window).uid !in unavailableWindowUids) return candidate
            candidate = timeline.getNextWindowIndex(candidate, repeatMode, player.shuffleModeEnabled)
        }
        return C.INDEX_UNSET
    }

    private fun sourceResolutionFailure(error: Throwable): SourceResolutionException? {
        var cause: Throwable? = error
        // Platform wrappers have shallow chains; cap traversal in case a custom cause is cyclic.
        repeat(16) {
            val current = cause ?: return null
            if (current is SourceResolutionException) return current
            cause = current.cause
        }
        return null
    }

    private fun startPeriodicPositionPersistence() {
        serviceScope.launch {
            while (isActive) {
                delay(POSITION_SAVE_INTERVAL_MS)
                if (queueDirty && queueSaveJob?.isActive != true) {
                    persistQueue()
                } else if (player.isPlaying || saveWarning != null) {
                    persistPosition()
                }
            }
        }
    }

    private fun startPeriodicPlaybackAnalytics() {
        analyticsLoopJob =
            serviceScope.launch {
                while (isActive) {
                    // Handler delays count uptime. Reconcile elapsed time after device sleep, too.
                    sleepTimerSession.handle(TimerEvent.CLOCK)
                    samplePlaybackAnalytics()
                    delay(ANALYTICS_SAMPLE_INTERVAL_MS)
                }
            }
    }

    private fun requestPlaybackAnalyticsSample() {
        serviceScope.launch {
            samplePlaybackAnalytics()
        }
    }

    private suspend fun samplePlaybackAnalytics() {
        analyticsMutex.withLock {
            // A clear or replacement racing with the write is rejected by the DataStore transaction.
            val generation = try {
                libraryStateRepository.readListeningDataGeneration()
            } catch (_: IOException) {
                return
            }
            val batch = playbackAnalyticsSampler.sample(capturePlaybackSample(), generation) ?: return
            // Once consumed by the tracker, a batch must survive unbinding the last controller.
            withContext(Dispatchers.IO + NonCancellable) {
                writePlaybackBatch(libraryStateRepository, batch)
            }
        }
    }

    private fun capturePlaybackSample(): PlaybackProgressSample {
        val mediaItem = player.currentMediaItem
        val key = mediaItem?.sourcePlaybackKey()
        val status = key?.let(sourceStatuses::get)
        val isSource = mediaItem?.localConfiguration?.uri?.scheme == SourceLocator.SCHEME
        return PlaybackProgressSample(
            mediaId = mediaItem?.mediaId,
            positionMs = player.currentPosition,
            durationMs = player.duration,
            isPlaying = player.isPlaying,
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            wallClockMs = System.currentTimeMillis(),
            occurrence = key,
            preview = isSource && (status?.resolved != true || status.preview || status.error != null),
        )
    }

    private companion object {
        // Keep final writes ordered with restores when Android recreates the service.
        val persistenceDispatcher = Dispatchers.IO.limitedParallelism(1)
        val lifecycleWrites = CoroutineScope(SupervisorJob() + persistenceDispatcher)
        const val QUEUE_SAVE_DEBOUNCE_MS = 300L
        const val WIDGET_UPDATE_DEBOUNCE_MS = 180L
        const val POSITION_SAVE_INTERVAL_MS = 5_000L
        const val ANALYTICS_SAMPLE_INTERVAL_MS = 1_000L
    }
}

private suspend fun writePlaybackBatch(repository: LibraryStateRepository, batch: PlaybackAnalyticsBatch) {
    try {
        batch.playedMediaId?.let { mediaId ->
            repository.recordPlayed(
                mediaId = mediaId,
                playedAtMs = batch.playedAtMs,
                expectedGeneration = batch.generation,
            )
        }
        batch.progress?.let { update ->
            repository.recordProgress(
                update = update,
                expectedGeneration = batch.generation,
            )
        }
    } catch (_: IOException) {
        // A storage failure must not end audio playback or the periodic sampling loop.
    }
}
