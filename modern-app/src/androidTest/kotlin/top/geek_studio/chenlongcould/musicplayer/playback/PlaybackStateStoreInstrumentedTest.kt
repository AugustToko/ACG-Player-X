package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.Context
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI
import top.geek_studio.chenlongcould.musicplayer.sources.SourceLocator

@RunWith(AndroidJUnit4::class)
@MediumTest
class PlaybackStateStoreInstrumentedTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun resetBeforeTest() {
        PlaybackStateStore(context).clear()
    }

    @After
    fun resetAfterTest() {
        PlaybackStateStore(context).clear()
    }

    @Test
    fun queuePositionAndModesSurviveNewStoreInstance() {
        val originalStore = PlaybackStateStore(context)
        assertTrue(
            originalStore.saveQueue(
                PlaybackQueueSnapshot(
                    items =
                        listOf(
                            queueItem("101", "First"),
                            queueItem("202", "Second"),
                        ),
                    currentIndex = 0,
                    positionMs = 1_000L,
                    repeatMode = Player.REPEAT_MODE_OFF,
                    shuffleEnabled = false,
                ),
            ),
        )
        assertTrue(
            originalStore.savePosition(
                PlaybackPositionSnapshot(
                    currentIndex = 1,
                    positionMs = 42_500L,
                    repeatMode = Player.REPEAT_MODE_ALL,
                    shuffleEnabled = true,
                ),
            ),
        )

        val restored = requireNotNull(PlaybackStateStore(context).restore())
        assertEquals(listOf("101", "202"), restored.mediaItems.map { it.mediaId })
        assertEquals("Second", restored.mediaItems[1].mediaMetadata.title?.toString())
        assertEquals(1, restored.currentIndex)
        assertEquals(42_500L, restored.positionMs)
        assertEquals(Player.REPEAT_MODE_ALL, restored.repeatMode)
        assertTrue(restored.shuffleEnabled)
        assertEquals(1f, restored.playbackSpeed, 0f)
    }

    @Test
    fun mixedQueueRestoresSourceIdentityAndSpeedWithoutPersistingSignedStreamUrl() {
        val locator = SourceLocator("c97e8bbb-c7f9-4eb3-90f4-0e563d55292c", "track/青鸟")
        val remote = queueItem(locator.mediaId, "Online song").copy(contentUri = locator.uri, folderPath = null)
        val store = PlaybackStateStore(context)
        assertTrue(store.saveQueue(PlaybackQueueSnapshot(
            items = listOf(queueItem("101", "Local song"), remote), currentIndex = 1, positionMs = 21_500L,
            repeatMode = Player.REPEAT_MODE_ALL, shuffleEnabled = false, playbackSpeed = 1.25f,
        )))
        val restored = requireNotNull(PlaybackStateStore(context).restore())
        assertEquals(2, restored.mediaItems.size)
        assertEquals(locator.mediaId, restored.mediaItems[1].mediaId)
        assertEquals(locator.uri, restored.mediaItems[1].localConfiguration?.uri.toString())
        assertEquals(locator.uri, restored.mediaItems[1].mediaMetadata.extras?.getString(MEDIA_EXTRA_CONTENT_URI))
        assertEquals(1.25f, restored.playbackSpeed, 0f)
        assertEquals(21_500L, restored.positionMs)

        assertTrue(store.savePosition(PlaybackPositionSnapshot(1, 22_000L, Player.REPEAT_MODE_ALL, false, 1.5f)))
        assertEquals(1.5f, requireNotNull(PlaybackStateStore(context).restore()).playbackSpeed, 0f)
    }

    @Test
    fun corruptQueueIsDiscardedInsteadOfCrashingNextLaunch() {
        val preferences =
            context.getSharedPreferences(PLAYBACK_PREFERENCES_NAME, Context.MODE_PRIVATE)
        assertTrue(
            preferences.edit()
                .putString(QUEUE_KEY, "{not-valid-json")
                .commit(),
        )

        assertNull(PlaybackStateStore(context).restore())
        assertFalse(preferences.contains(QUEUE_KEY))
    }

    private fun queueItem(
        mediaId: String,
        title: String,
    ): PersistedQueueItem =
        PersistedQueueItem(
            mediaId = mediaId,
            contentUri = "content://test/audio/$mediaId",
            title = title,
            artist = "Artist $mediaId",
            album = "Album",
            artworkUri = null,
            folderPath = "Music/Test",
        )

    private companion object {
        const val PLAYBACK_PREFERENCES_NAME = "playback_restore_state"
        const val QUEUE_KEY = "queue"
    }
}
