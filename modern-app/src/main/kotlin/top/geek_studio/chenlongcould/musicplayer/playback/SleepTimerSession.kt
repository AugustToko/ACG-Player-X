package top.geek_studio.chenlongcould.musicplayer.playback

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val sleepTimerCommand = SessionCommand(
    "top.geek_studio.chenlongcould.musicplayer.SET_SLEEP_TIMER",
    Bundle.EMPTY,
)

internal const val TIMER_MODE = "acg.sleep.mode"
internal const val TIMER_MINUTES = "acg.sleep.minutes"
internal const val TIMER_OFF = "off"
internal const val TIMER_COUNTDOWN = "countdown"
internal const val TIMER_END_OF_TRACK = "endOfTrack"
private const val TIMER_DEADLINE = "acg.sleep.deadline"

internal fun Bundle.timerRequest(nowMs: Long): SleepTimer? =
    when (getString(TIMER_MODE)) {
        TIMER_OFF -> SleepTimer.Off
        TIMER_END_OF_TRACK -> SleepTimer.EndOfTrack
        TIMER_COUNTDOWN -> SleepTimer.countdown(getInt(TIMER_MINUTES), nowMs)
        else -> null
    }

internal fun Bundle.putSleepTimer(timer: SleepTimer) {
    when (timer) {
        SleepTimer.Off -> putString(TIMER_MODE, TIMER_OFF)
        SleepTimer.EndOfTrack -> putString(TIMER_MODE, TIMER_END_OF_TRACK)
        is SleepTimer.Countdown -> {
            putString(TIMER_MODE, TIMER_COUNTDOWN)
            putLong(TIMER_DEADLINE, timer.deadlineElapsedRealtimeMs)
        }
    }
}

internal fun Bundle.currentSleepTimer(): SleepTimer =
    when (getString(TIMER_MODE)) {
        TIMER_END_OF_TRACK -> SleepTimer.EndOfTrack
        TIMER_COUNTDOWN -> getLong(TIMER_DEADLINE).takeIf { it > 0L }
            ?.let { SleepTimer.Countdown(it) } ?: SleepTimer.Off
        else -> SleepTimer.Off
    }

/** All mutations run on the service's player looper, including controller callbacks and expiry. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SleepTimerSession(
    private val packageName: String,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val ready: () -> Boolean,
    private val publish: () -> Unit,
) : MediaSession.Callback {
    var timer: SleepTimer = SleepTimer.Off
        private set
    private var deadlineJob: Job? = null

    private fun ownsSession(controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid() && controller.packageName == packageName && controller.isPackageNameVerified

    override fun onConnectAsync(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.ConnectionResult> {
        if (!ownsSession(controller)) return super.onConnectAsync(session, controller)
        val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            .add(sleepTimerCommand)
            .build()
        return Futures.immediateFuture(
            MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(commands)
                .build(),
        )
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        // Legacy controllers may send arbitrary custom actions even when we didn't advertise them.
        if (!ownsSession(controller)) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
        }
        if (customCommand.customAction != sleepTimerCommand.customAction) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
        val requested = args.timerRequest(SystemClock.elapsedRealtime())
            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        if (requested != SleepTimer.Off &&
            (!ready() || player.currentMediaItem == null || player.playbackState == Player.STATE_ENDED ||
                player.playerError != null)
        ) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        }

        replace(requested)
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    /** Returns true when the timer consumed the event, e.g. suppressing an automatic error skip. */
    fun handle(event: TimerEvent): Boolean {
        val action = timer.action(event, SystemClock.elapsedRealtime())
        if (action == TimerAction.KEEP) return false
        replace(SleepTimer.Off)
        if (action == TimerAction.PAUSE && player.playWhenReady) player.pause()
        return action == TimerAction.PAUSE
    }

    private fun replace(next: SleepTimer) {
        val previous = timer
        timer = next
        deadlineJob?.cancel()
        deadlineJob = null
        if ((previous == SleepTimer.EndOfTrack) != (next == SleepTimer.EndOfTrack)) {
            // Stop at the renderer's actual boundary, even with unknown duration or repeat-one.
            // Ordinary countdowns never rebuild, seek or interrupt the prebuffered playlist.
            player.setPauseAtEndOfMediaItems(next == SleepTimer.EndOfTrack)
        }
        if (next is SleepTimer.Countdown) {
            deadlineJob = scope.launch {
                while (timer === next) {
                    val waitMs = next.remainingMs(SystemClock.elapsedRealtime())
                    if (waitMs == 0L) {
                        handle(TimerEvent.CLOCK)
                        break
                    }
                    delay(waitMs)
                }
            }
        }
        publish()
    }

    fun release() {
        deadlineJob?.cancel()
        deadlineJob = null
        timer = SleepTimer.Off
    }
}
