package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import top.geek_studio.chenlongcould.musicplayer.data.externalAudioItem
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI
import top.geek_studio.chenlongcould.musicplayer.sources.SourceLocator
import top.geek_studio.chenlongcould.musicplayer.sources.SourceTrack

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
    fun queueSnapshotRestoresSelectedOccurrenceAfterSkippingATemporaryItem() {
        val track = SourceTrack(
            sourceId = "c97e8bbb-c7f9-4eb3-90f4-0e563d55292c",
            id = "repeat",
            title = "First occurrence",
            artist = "Artist",
            album = "Album",
            durationMs = 180_000L,
        )
        val localArt = "content://test/artwork/42"
        val signedArt = "https://example.test/cover.jpg?sig=ephemeral"
        val queue = listOf(
            track.copy(artworkUrl = localArt).toMediaItem(),
            MediaItem.fromUri("content://test/non-persistable"),
            track.copy(title = "Selected occurrence", artworkUrl = signedArt).toMediaItem(),
            track.copy(id = "next", title = "Following song").toMediaItem(),
        )
        lateinit var captured: CapturedPlaybackQueue
        var seekedPosition: PlaybackPositionSnapshot? = null
        var temporaryPosition: PlaybackPositionSnapshot? = null
        var replacedPosition: PlaybackPositionSnapshot? = null
        lateinit var temporarySnapshot: PlaybackQueueSnapshot
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val player = ExoPlayer.Builder(context).build()
            try {
                player.setMediaItems(queue, 2, 21_500L)
                captured = player.captureQueueSnapshot()
                player.seekTo(2, 32_500L)
                seekedPosition = captured.positions.capture(player)

                player.seekTo(1, 8_000L)
                temporaryPosition = captured.positions.capture(player)
                temporarySnapshot = player.captureQueueSnapshot().snapshot

                player.setMediaItems(queue.reversed(), 0, 6_000L)
                replacedPosition = captured.positions.capture(player)
            } finally {
                player.release()
            }
        }

        val store = PlaybackStateStore(context)
        assertTrue(store.saveQueue(captured.snapshot))
        val preferences = context.getSharedPreferences(PLAYBACK_PREFERENCES_NAME, Context.MODE_PRIVATE)
        val onDisk = JSONArray(requireNotNull(preferences.getString(QUEUE_KEY, null)))
        assertEquals(localArt, onDisk.getJSONObject(0).optString("artwork_uri"))
        assertFalse(onDisk.getJSONObject(1).has("artwork_uri"))
        assertEquals(1, captured.snapshot.currentIndex)
        assertEquals(21_500L, captured.snapshot.positionMs)
        assertNull(temporaryPosition)
        assertEquals(0L, temporarySnapshot.positionMs)
        assertNull(replacedPosition)
        assertTrue(store.savePosition(requireNotNull(seekedPosition)))

        // Older releases saved remote artwork. A restore must not issue another request for it.
        onDisk.getJSONObject(1).put("artwork_uri", signedArt)
        assertTrue(preferences.edit().putString(QUEUE_KEY, onDisk.toString()).commit())
        val restored = requireNotNull(PlaybackStateStore(context).restore())
        assertEquals(listOf(track.mediaId, track.mediaId, queue.last().mediaId), restored.mediaItems.map { it.mediaId })
        assertEquals(1, restored.currentIndex)
        assertEquals(localArt, restored.mediaItems[0].mediaMetadata.artworkUri.toString())
        assertNull(restored.mediaItems[restored.currentIndex].mediaMetadata.artworkUri)
        assertEquals("Selected occurrence", restored.mediaItems[restored.currentIndex].mediaMetadata.title?.toString())
        assertEquals(32_500L, restored.positionMs)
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

    @Test
    fun transientAudioWithMetadataIsNeverIncludedInTheRestoreQueue() {
        val item = externalAudioItem(Uri.parse("content://temporary/recording"), "Temporary", null, null)
        lateinit var snapshot: PlaybackQueueSnapshot
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val player = ExoPlayer.Builder(context).build()
            try {
                player.setMediaItem(item)
                snapshot = player.captureQueueSnapshot().snapshot
            } finally {
                player.release()
            }
        }
        assertTrue(snapshot.items.isEmpty())
        assertTrue(PlaybackStateStore(context).saveQueue(snapshot))
        assertNull(PlaybackStateStore(context).restore())
    }

    @Test
    fun invalidRowsAreSkippedWithoutMovingTheResumePointToAnotherOccurrence() {
        val store = PlaybackStateStore(context)
        val prefs = context.getSharedPreferences(PLAYBACK_PREFERENCES_NAME, Context.MODE_PRIVATE)
        val queue = PlaybackQueueSnapshot(
            items = listOf(queueItem("1", "First"), queueItem("1", "Second"), queueItem("1", "Third")),
            currentIndex = 1,
            positionMs = 12_000L,
            repeatMode = Player.REPEAT_MODE_ALL,
            shuffleEnabled = false,
        )
        assertTrue(store.saveQueue(queue))
        val rows = JSONArray(requireNotNull(prefs.getString(QUEUE_KEY, null)))
        rows.put(0, "malformed")
        assertTrue(prefs.edit().putString(QUEUE_KEY, rows.toString()).putString("playback_speed", "bad").commit())
        val restored = requireNotNull(store.restore())
        assertEquals(2, restored.mediaItems.size)
        assertEquals(0, restored.currentIndex)
        assertEquals("Second", restored.mediaItems[0].mediaMetadata.title.toString())
        assertEquals(12_000L, restored.positionMs)
        assertEquals(1f, restored.playbackSpeed, 0f)

        rows.getJSONObject(1).put("content_uri", "https://example.invalid/expired?sig=old")
        assertTrue(prefs.edit().putString(QUEUE_KEY, rows.toString()).commit())
        val fallback = requireNotNull(store.restore())
        assertEquals("Third", fallback.mediaItems.single().mediaMetadata.title.toString())
        assertEquals(0L, fallback.positionMs)
    }

    @Test
    fun rawStreamingUrlsAndMismatchedSourceIdentitiesAreRejectedBeforeCommit() {
        val store = PlaybackStateStore(context)
        val locator = SourceLocator("c97e8bbb-c7f9-4eb3-90f4-0e563d55292c", "song")
        val queue = PlaybackQueueSnapshot(
            items = listOf(queueItem("original", "Saved")),
            currentIndex = 0,
            positionMs = 2_000L,
            repeatMode = Player.REPEAT_MODE_OFF,
            shuffleEnabled = false,
        )
        assertTrue(store.saveQueue(queue))
        for (uri in listOf("https://example.invalid/audio?sig=signed", locator.uri)) {
            assertFalse(store.saveQueue(queue.copy(items = listOf(queueItem("wrong", "Invalid").copy(contentUri = uri)))))
        }
        val restored = requireNotNull(store.restore())
        assertEquals("original", restored.mediaItems.single().mediaId)
        assertEquals(2_000L, restored.positionMs)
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
