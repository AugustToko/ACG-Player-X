package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.geek_studio.chenlongcould.musicplayer.MainActivity

@RunWith(AndroidJUnit4::class)
@MediumTest
class SleepTimerSessionInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun validatedDeadlineSurvivesControllerReplacementAndCanBeCancelledElsewhere() {
        val first = connect()
        var second: MediaController? = null
        var released = false
        try {
            resetQueue(first)
            assertTrue(main { first.isSessionCommandAvailable(sleepTimerCommand) })
            assertEquals(SessionError.ERROR_INVALID_STATE, send(first, TIMER_END_OF_TRACK))
            installQueue(first)

            val start = SystemClock.elapsedRealtime()
            assertEquals(SessionResult.RESULT_SUCCESS, send(first, TIMER_COUNTDOWN, 15))
            awaitState(first) { it.sessionExtras.currentSleepTimer() is SleepTimer.Countdown }
            val timer = main { first.sessionExtras.currentSleepTimer() as SleepTimer.Countdown }
            val duration = 15 * 60_000L
            assertTrue(timer.deadlineElapsedRealtimeMs in (start + duration)..(SystemClock.elapsedRealtime() + duration))
            for (bad in listOf(null, 0, -1, 1_441)) {
                assertEquals(SessionError.ERROR_BAD_VALUE, send(first, TIMER_COUNTDOWN, bad))
            }
            assertEquals(SessionError.ERROR_BAD_VALUE, send(first, "unknown"))

            val replacement = connect()
            second = replacement
            main { first.release() }
            released = true
            awaitState(replacement) { it.sessionExtras.currentSleepTimer() == timer }
            assertFalse(main { replacement.playWhenReady })
            assertEquals(SessionResult.RESULT_SUCCESS, send(replacement, TIMER_OFF))
            awaitState(replacement) { it.sessionExtras.currentSleepTimer() == SleepTimer.Off }
            assertEquals(2, main { replacement.mediaItemCount })
        } finally {
            if (!released) cleanUp(first)
            second?.let(::cleanUp)
        }
    }

    @Test
    fun endOfTrackSurvivesSeekAndReorderAndCancelsOnSkipRemovalOrClear() {
        val controller = connect()
        try {
            resetQueue(controller)
            installQueue(controller)
            assertEquals(SessionResult.RESULT_SUCCESS, send(controller, TIMER_END_OF_TRACK))
            awaitState(controller) { it.sessionExtras.currentSleepTimer() == SleepTimer.EndOfTrack }
            main {
                controller.seekTo(1_000L)
                controller.moveMediaItem(0, 1)
            }
            // A round trip to the service after the edit ensures the check does not only see
            // MediaController's locally predicted playlist.
            assertEquals(SessionError.ERROR_BAD_VALUE, send(controller, "barrier"))
            assertEquals(SleepTimer.EndOfTrack, main { controller.sessionExtras.currentSleepTimer() })
            assertEquals("timer-a", main { controller.currentMediaItem?.mediaId })

            main { controller.seekToDefaultPosition(0) }
            awaitState(controller) {
                it.sessionExtras.getString(SESSION_SOURCE_MEDIA_ID) == "timer-b" &&
                    it.sessionExtras.currentSleepTimer() == SleepTimer.Off
            }
            assertEquals(SessionResult.RESULT_SUCCESS, send(controller, TIMER_END_OF_TRACK))
            awaitState(controller) { it.sessionExtras.currentSleepTimer() == SleepTimer.EndOfTrack }
            main { controller.removeMediaItem(0) }
            awaitState(controller) {
                it.sessionExtras.getString(SESSION_SOURCE_MEDIA_ID) == "timer-a" &&
                    it.sessionExtras.currentSleepTimer() == SleepTimer.Off
            }

            assertEquals(SessionResult.RESULT_SUCCESS, send(controller, TIMER_COUNTDOWN, 7))
            awaitState(controller) { it.sessionExtras.currentSleepTimer() is SleepTimer.Countdown }
            main { controller.clearMediaItems() }
            awaitState(controller) {
                it.sessionExtras.getString(SESSION_SOURCE_MEDIA_ID) == null &&
                    it.sessionExtras.currentSleepTimer() == SleepTimer.Off
            }
        } finally {
            cleanUp(controller)
        }
    }

    @Test
    fun endOfTrackPausesRealAudioEvenInRepeatOneWithoutReplacingTheQueue() {
        // Foreground activity permits audio focus on API 35+. No storage permission or network.
        ActivityScenario.launch(MainActivity::class.java).use {
            val file = File.createTempFile("sleep-timer", ".wav", context.cacheDir)
            val controller = connect()
            try {
                file.writeBytes(silentWave())
                resetQueue(controller)
                installQueue(controller, Uri.fromFile(file))
                main { controller.repeatMode = Player.REPEAT_MODE_ONE }
                assertEquals(SessionResult.RESULT_SUCCESS, send(controller, TIMER_END_OF_TRACK))
                awaitState(controller) { it.sessionExtras.currentSleepTimer() == SleepTimer.EndOfTrack }
                main {
                    controller.prepare()
                    controller.play()
                }
                awaitState(controller) { it.sessionExtras.currentSleepTimer() == SleepTimer.Off }
                awaitState(controller) { !it.playWhenReady }
                main {
                    assertNull(controller.playerError)
                    assertEquals(Player.REPEAT_MODE_ONE, controller.repeatMode)
                    assertEquals(2, controller.mediaItemCount)
                    assertEquals("timer-a", controller.currentMediaItem?.mediaId)
                    assertFalse(controller.isPlaying)
                }
            } finally {
                cleanUp(controller)
                file.delete()
            }
        }
    }

    private fun connect(): MediaController {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val pending = MediaController.Builder(context, token)
            .setApplicationLooper(Looper.getMainLooper())
            .buildAsync()
        try {
            val controller = pending.get(15, TimeUnit.SECONDS)
            awaitState(controller) { it.sessionExtras.getBoolean(SESSION_QUEUE_READY) }
            assertNull(main { controller.sessionExtras.getString(SESSION_QUEUE_RESTORE_ERROR) })
            return controller
        } catch (failure: Throwable) {
            main { MediaController.releaseFuture(pending) }
            throw failure
        }
    }

    private fun resetQueue(controller: MediaController) {
        main {
            controller.pause()
            controller.stop()
            controller.clearMediaItems()
            controller.repeatMode = Player.REPEAT_MODE_OFF
            controller.shuffleModeEnabled = false
        }
        assertEquals(SessionResult.RESULT_SUCCESS, send(controller, TIMER_OFF))
        awaitState(controller) {
            it.sessionExtras.getString(SESSION_SOURCE_MEDIA_ID) == null &&
                it.sessionExtras.currentSleepTimer() == SleepTimer.Off
        }
    }

    private fun installQueue(controller: MediaController, uri: Uri = Uri.parse("content://test/idle")) {
        main {
            controller.setMediaItems(
                listOf("timer-a", "timer-b").map { MediaItem.Builder().setMediaId(it).setUri(uri).build() },
                0,
                0L,
            )
        }
        awaitState(controller) { it.sessionExtras.getString(SESSION_SOURCE_MEDIA_ID) == "timer-a" }
    }

    private fun send(controller: MediaController, mode: String, minutes: Int? = null): Int =
        main {
            controller.sendCustomCommand(sleepTimerCommand, Bundle().apply {
                putString(TIMER_MODE, mode)
                minutes?.let { putInt(TIMER_MINUTES, it) }
            })
        }.get(10, TimeUnit.SECONDS).resultCode

    private fun awaitState(controller: MediaController, predicate: (MediaController) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (main {
                    check(controller.isConnected) { "MediaController disconnected while waiting for session state" }
                    predicate(controller)
                }
            ) return
            SystemClock.sleep(25L)
        }
        val details = main {
            "state=${controller.playbackState}, error=${controller.playerError?.errorCode}, " +
                "timer=${controller.sessionExtras.currentSleepTimer()}"
        }
        throw AssertionError("MediaSession state timeout. $details")
    }

    private fun cleanUp(controller: MediaController) {
        main {
            controller.pause()
            controller.stop()
            controller.repeatMode = Player.REPEAT_MODE_OFF
            controller.clearMediaItems()
            controller.release()
        }
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun silentWave(): ByteArray {
        val bytes = 16_000
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + bytes)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(8_000)
            putInt(16_000)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(bytes)
        }.array()
    }
}
