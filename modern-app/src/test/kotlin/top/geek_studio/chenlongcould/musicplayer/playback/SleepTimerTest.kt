package top.geek_studio.chenlongcould.musicplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepTimerTest {
    @Test
    fun presetsAndCustomMinutesUseElapsedDeadlines() {
        for (minutes in listOf(1, 7, 15, 30, 60, 1_440)) {
            val timer = requireNotNull(SleepTimer.countdown(minutes, 123_456L))
            val expected = 123_456L + 60_000L * minutes
            assertEquals(expected, timer.deadlineElapsedRealtimeMs)
            assertEquals(1L, timer.remainingMs(expected - 1))
            assertEquals(0L, timer.remainingMs(expected))
            assertEquals(0L, timer.remainingMs(expected + 1))
            assertEquals(TimerAction.KEEP, timer.action(TimerEvent.CLOCK, expected - 1))
            assertEquals(TimerAction.PAUSE, timer.action(TimerEvent.CLOCK, expected))
            assertEquals(TimerAction.PAUSE, timer.action(TimerEvent.CLOCK, expected + 99_999))
        }
    }

    @Test
    fun badValuesAndOverflowCannotBecomeImmediateStops() {
        for (minutes in listOf(Int.MIN_VALUE, -1, 0, 1_441, Int.MAX_VALUE)) {
            assertNull(SleepTimer.countdown(minutes, 100L))
        }
        assertNull(SleepTimer.countdown(1, -1L))
        assertNull(SleepTimer.countdown(1, Long.MAX_VALUE))
    }

    @Test
    fun countdownSurvivesSkipsAndFailuresButAnEmptyQueueClearsIt() {
        val timer = requireNotNull(SleepTimer.countdown(1, 0L))
        assertEquals(TimerAction.KEEP, timer.action(TimerEvent.TRACK_CHANGED, 15_000L))
        assertEquals(TimerAction.KEEP, timer.action(TimerEvent.TRACK_ENDED, 16_000L))
        assertEquals(TimerAction.KEEP, timer.action(TimerEvent.PLAYBACK_FAILED, 17_000L))
        assertEquals(TimerAction.PAUSE, timer.action(TimerEvent.TRACK_ENDED, 60_000L))
        assertEquals(TimerAction.CANCEL, timer.action(TimerEvent.QUEUE_CLEARED, 20_000L))
    }

    @Test
    fun endOfTrackStopsOnCompletionOrFailureButDoesNotOverrideAManualChange() {
        val timer = SleepTimer.EndOfTrack
        assertEquals(TimerAction.KEEP, timer.action(TimerEvent.CLOCK, Long.MAX_VALUE))
        assertEquals(TimerAction.PAUSE, timer.action(TimerEvent.TRACK_ENDED, 1L))
        assertEquals(TimerAction.PAUSE, timer.action(TimerEvent.PLAYBACK_FAILED, 1L))
        assertEquals(TimerAction.CANCEL, timer.action(TimerEvent.TRACK_CHANGED, 1L))
        assertEquals(TimerAction.CANCEL, timer.action(TimerEvent.QUEUE_CLEARED, 1L))
    }

    @Test
    fun anInactiveTimerNeverPausesPlayback() {
        for (event in TimerEvent.entries) {
            assertEquals(TimerAction.KEEP, SleepTimer.Off.action(event, Long.MAX_VALUE))
        }
    }
}
