package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.glance.appwidget.updateAll
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.geek_studio.chenlongcould.musicplayer.data.LibraryStateRepository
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
    private lateinit var playbackStateStore: PlaybackStateStore
    private lateinit var playbackWidgetStateStore: PlaybackWidgetStateStore
    private lateinit var libraryStateRepository: LibraryStateRepository
    private var mediaSession: MediaSession? = null
    private var committedPositions: PersistedQueuePositions? = null
    private var queueSaveJob: Job? = null
    private var positionSaveJob: Job? = null
    private var widgetUpdateJob: Job? = null
    private var analyticsLoopJob: Job? = null
    private val sourceStatuses = object : LinkedHashMap<String, Pair<Boolean, String?>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Boolean, String?>>?): Boolean =
            size > 64
    }

    private val playerListener =
        object : Player.Listener {
            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                publishSourceStatus()
                playbackAnalyticsSampler.onMediaItemTransition()
                requestPlaybackAnalyticsSample()
            }

            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                    persistQueue()
                }
                if (
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                    events.contains(Player.EVENT_REPEAT_MODE_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED) ||
                    events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) ||
                    events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                ) {
                    persistPosition()
                }
                if (
                    events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_MEDIA_METADATA_CHANGED) ||
                    events.contains(Player.EVENT_IS_PLAYING_CHANGED)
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
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        sourceMediaDataSourceFactory(this, SourceRepository(this)) { mediaId, preview, error ->
                            serviceScope.launch {
                                sourceStatuses[mediaId] = preview to error
                                publishSourceStatus()
                            }
                        },
                    ),
                )
                .build()
                .apply {
                    setAudioAttributes(audioAttributes, true)
                    setHandleAudioBecomingNoisy(true)
                    addListener(playerListener)
                }

        mediaSession =
            MediaSession.Builder(this, player)
                .build()

        publishWidgetState()
        restorePlaybackState()
        startPeriodicPositionPersistence()
        startPeriodicPlaybackAnalytics()
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistPosition(lifecycleWrites)
        requestPlaybackAnalyticsSample()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        queueSaveJob?.cancel()
        positionSaveJob?.cancel()
        widgetUpdateJob?.cancel()
        analyticsLoopJob?.cancel()
        persistPosition(lifecycleWrites)
        playbackWidgetStateStore.write(
            player.toPlaybackWidgetState().copy(isPlaying = false),
        )
        player.removeListener(playerListener)
        mediaSession?.release()
        mediaSession = null
        player.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun restorePlaybackState() {
        serviceScope.launch {
            val restored =
                withContext(persistenceDispatcher) {
                    playbackStateStore.restore()
                } ?: return@launch

            if (player.mediaItemCount != 0) return@launch

            player.repeatMode = restored.repeatMode
            player.setPlaybackSpeed(restored.playbackSpeed)
            player.shuffleModeEnabled = restored.shuffleEnabled
            player.setMediaItems(
                restored.mediaItems,
                restored.currentIndex,
                restored.positionMs,
            )
            player.prepare()
            player.pause()
            publishWidgetState()
            requestPlaybackAnalyticsSample()
        }
    }

    private fun persistQueue() {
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
                if (queuePersisted) {
                    committedPositions = captured.positions
                    persistPosition()
                }
            }
    }

    private fun persistPosition(scope: CoroutineScope = serviceScope) {
        val snapshot = committedPositions?.capture(player) ?: return
        positionSaveJob?.cancel()
        positionSaveJob = scope.launch(persistenceDispatcher) {
            playbackStateStore.savePosition(snapshot)
        }
    }

    private fun publishWidgetState() {
        val snapshot = player.toPlaybackWidgetState()
        widgetUpdateJob?.cancel()
        widgetUpdateJob =
            serviceScope.launch {
                delay(WIDGET_UPDATE_DEBOUNCE_MS)
                withContext(Dispatchers.IO) {
                    playbackWidgetStateStore.write(snapshot)
                }
                PlaybackWidget().updateAll(this@PlaybackService)
            }
    }

    private fun publishSourceStatus() {
        val mediaId = player.currentMediaItem?.mediaId
        val status = mediaId?.let(sourceStatuses::get)
        mediaSession?.setSessionExtras(Bundle().apply {
            putString(SESSION_SOURCE_MEDIA_ID, mediaId)
            putBoolean(SESSION_SOURCE_PREVIEW, status?.first == true)
            putString(SESSION_SOURCE_ERROR, status?.second)
        })
    }

    private fun startPeriodicPositionPersistence() {
        serviceScope.launch {
            while (isActive) {
                delay(POSITION_SAVE_INTERVAL_MS)
                if (player.mediaItemCount > 0) {
                    persistPosition()
                }
            }
        }
    }

    private fun startPeriodicPlaybackAnalytics() {
        analyticsLoopJob =
            serviceScope.launch {
                while (isActive) {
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
            // Capture the persisted generation before sampling. A clear/replace racing with the
            // following IO writes is rejected inside the repository's DataStore transaction.
            val generation = libraryStateRepository.readListeningDataGeneration()
            val mediaId = player.currentMediaItem?.mediaId
            val isPreview = mediaId?.let { sourceStatuses[it]?.first } == true
            val batch =
                playbackAnalyticsSampler.sample(
                    sample =
                        PlaybackProgressSample(
                            mediaId = mediaId,
                            positionMs = player.currentPosition,
                            // Finishing a preview must not mark the complete song as listened through.
                            durationMs = if (isPreview) {
                                C.TIME_UNSET
                            } else player.duration,
                            isPlaying = player.isPlaying,
                            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                            wallClockMs = System.currentTimeMillis(),
                        ),
                    currentGeneration = generation,
                ) ?: return

            // A tracker may retain a previously known duration; also guard the durable update.
            // Capture the source status on the player thread before switching to IO.
            val progress = batch.progress?.let { update ->
                if (sourceStatuses[update.mediaId]?.first == true) {
                    update.copy(completed = false, durationMs = 0L)
                } else update
            }

            withContext(Dispatchers.IO) {
                batch.playedMediaId?.let { mediaId ->
                    libraryStateRepository.recordPlayed(
                        mediaId = mediaId,
                        playedAtMs = batch.playedAtMs,
                        expectedGeneration = batch.generation,
                    )
                }
                progress?.let { update ->
                    libraryStateRepository.recordProgress(
                        update = update,
                        expectedGeneration = batch.generation,
                    )
                }
            }
        }
    }

    private companion object {
        // Keep final writes ordered with restores when Android recreates the service.
        val persistenceDispatcher = Dispatchers.IO.limitedParallelism(1)
        val lifecycleWrites = CoroutineScope(persistenceDispatcher)
        const val QUEUE_SAVE_DEBOUNCE_MS = 300L
        const val WIDGET_UPDATE_DEBOUNCE_MS = 180L
        const val POSITION_SAVE_INTERVAL_MS = 5_000L
        const val ANALYTICS_SAMPLE_INTERVAL_MS = 1_000L
    }
}
