package top.geek_studio.chenlongcould.musicplayer.benchmark

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@LargeTest
class PlaybackProcessRecoveryTest {
    private lateinit var device: UiDevice

    @Before
    fun setUp() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        clearTargetPackage()
        shell("pm grant $TARGET_PACKAGE $AUDIO_LIBRARY_PERMISSION")
        launchTargetAndWaitForLibrary()
    }

    @After
    fun tearDown() {
        shell("am force-stop $TARGET_PACKAGE")
        clearTargetPackage()
    }

    @Test
    fun forceStopRestoresQueueAndPlaybackModes() {
        val searchField =
            requireUiObject(
                selector = By.clazz(EDIT_TEXT_CLASS),
                message = "Music library search field was not visible",
            )
        searchField.click()
        searchField.text = SONG_QUERY
        requireUiObject(
            selector = By.text(SONG_TITLE),
            message = "Benchmark song was not visible after filtering",
        )
        // Use ImeAction.Search rather than Back. Some Samsung IMEs route Back to the Activity
        // before consuming it, and clearing focus invalidates the old accessibility node.
        Thread.sleep(IME_SETTLE_MS)
        device.pressEnter()
        device.waitForIdle()
        requireUiObject(
            selector = By.text(SONG_TITLE),
            message = "Benchmark song disappeared after hiding the keyboard",
        ).click()
        device.waitForIdle()

        openDestination("播放")
        requireUiObject(By.text(SONG_TITLE), "Now-playing metadata did not appear")

        requireAfterVerticalScroll(By.desc("随机播放").clickable(true), "Shuffle control was not visible").click()
        requireUiObject(repeatControl, "Repeat control was not visible").click()
        requirePlaybackModes("before force-stop")

        Thread.sleep(PERSISTENCE_SETTLE_MS)
        shell("am force-stop $TARGET_PACKAGE")
        Thread.sleep(FORCE_STOP_SETTLE_MS)

        launchTargetAndWaitForLibrary()
        openDestination("播放")

        requireUiObject(By.text(SONG_TITLE), "Queue item was not restored after force-stop")
        requirePlaybackModes("after force-stop")
    }

    private fun launchTargetAndWaitForLibrary() {
        shell("am start -W -n $TARGET_PACKAGE/.MainActivity")
        requireUiObject(
            selector = By.textContains("$LARGE_LIBRARY_SONG_COUNT 首"),
            message = "Benchmark library did not become ready",
            timeoutMs = LARGE_LIBRARY_TIMEOUT_MS,
        )
        device.waitForIdle()
    }

    private fun openDestination(label: String) {
        requireUiObject(
            selector = By.text(label),
            message = "Navigation destination was not visible: $label",
        ).click()
        device.waitForIdle()
    }

    private fun requirePlaybackModes(stage: String) {
        // Scroll to each row once, then wait for its value without scrolling past it.
        requireAfterVerticalScroll(repeatControl, "Repeat control was not visible $stage")
        requireUiObject(By.text("循环"), "Repeat-all mode was not active $stage")
        requireAfterVerticalScroll(By.text("播放模式"), "Playback mode was not visible $stage")
        requireUiObject(By.text("随机播放"), "Shuffle mode was not active $stage")
    }

    private fun requireAfterVerticalScroll(
        selector: BySelector,
        message: String,
    ): UiObject2 {
        repeat(MAX_SCROLL_ATTEMPTS) {
            device.wait(Until.findObject(selector), SCROLL_LOOKUP_TIMEOUT_MS)?.let { return it }
            device.swipe(
                device.displayWidth / 2,
                (device.displayHeight * SCROLL_START_FRACTION).toInt(),
                device.displayWidth / 2,
                (device.displayHeight * SCROLL_END_FRACTION).toInt(),
                SCROLL_STEPS,
            )
            device.waitForIdle()
        }
        return device.wait(Until.findObject(selector), SCROLL_LOOKUP_TIMEOUT_MS)
            ?: error(message)
    }

    private fun requireUiObject(
        selector: BySelector,
        message: String,
        timeoutMs: Long = UI_TIMEOUT_MS,
    ): UiObject2 =
        device.wait(Until.findObject(selector), timeoutMs)
            ?: error(message)

    private fun clearTargetPackage() {
        shell("pm clear $TARGET_PACKAGE")
    }

    private fun shell(command: String): String = device.executeShellCommand(command)

    private companion object {
        val repeatControl = By.desc("切换循环模式").clickable(true)
        const val EDIT_TEXT_CLASS = "android.widget.EditText"
        const val SONG_QUERY = "00001"
        const val SONG_TITLE = "Benchmark Song 00001"
        const val UI_TIMEOUT_MS = 15_000L
        const val LARGE_LIBRARY_TIMEOUT_MS = 35_000L
        const val IME_SETTLE_MS = 500L
        const val PERSISTENCE_SETTLE_MS = 2_000L
        const val FORCE_STOP_SETTLE_MS = 500L
        const val MAX_SCROLL_ATTEMPTS = 4
        const val SCROLL_LOOKUP_TIMEOUT_MS = 1_000L
        const val SCROLL_STEPS = 20
        const val SCROLL_START_FRACTION = 0.82f
        const val SCROLL_END_FRACTION = 0.28f
    }
}
