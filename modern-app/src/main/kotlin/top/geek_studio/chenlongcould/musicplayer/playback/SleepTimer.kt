package top.geek_studio.chenlongcould.musicplayer.playback

/** A deadline is relative to elapsedRealtime, independent of seeks, playback speed and wall time. */
sealed interface SleepTimer {
    data object Off : SleepTimer
    data object EndOfTrack : SleepTimer
    data class Countdown(val deadlineElapsedRealtimeMs: Long) : SleepTimer

    companion object {
        val allowedMinutes = 1..1_440

        internal fun countdown(minutes: Int, nowMs: Long): Countdown? {
            if (minutes !in allowedMinutes) return null
            val durationMs = minutes * 60_000L
            if (nowMs < 0 || nowMs > Long.MAX_VALUE - durationMs) return null
            return Countdown(nowMs + durationMs)
        }
    }
}

internal fun SleepTimer.remainingMs(nowMs: Long): Long =
    if (this is SleepTimer.Countdown) {
        (deadlineElapsedRealtimeMs - nowMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    } else 0L

internal enum class TimerEvent {
    CLOCK, TRACK_ENDED, TRACK_CHANGED, PLAYBACK_FAILED, QUEUE_CLEARED,
}

internal enum class TimerAction { KEEP, CANCEL, PAUSE }

/**
 * Countdown follows the listening session. EndOfTrack follows one queue occurrence, even in
 * repeat-one. A manual skip or removal cancels it. Seeking within the item does not.
 */
internal fun SleepTimer.action(event: TimerEvent, nowMs: Long): TimerAction =
    when {
        this == SleepTimer.Off -> TimerAction.KEEP
        event == TimerEvent.QUEUE_CLEARED -> TimerAction.CANCEL
        this is SleepTimer.Countdown -> if (remainingMs(nowMs) == 0L) TimerAction.PAUSE else TimerAction.KEEP
        event == TimerEvent.TRACK_ENDED || event == TimerEvent.PLAYBACK_FAILED -> TimerAction.PAUSE
        event == TimerEvent.TRACK_CHANGED -> TimerAction.CANCEL
        else -> TimerAction.KEEP
    }
