package top.geek_studio.chenlongcould.musicplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.data.ListeningDataGeneration

class SourcePlaybackTest {
    @Test
    fun delayedResolverStartAndOlderCompletionsCannotOverwriteARetry() {
        val first = SourceResolutionStatus("queue-1", "song", 10, resolved = true, preview = true)
        val retry = first.copy(requestId = 11, resolved = false, preview = false)
        val completion = retry.copy(resolved = true)
        assertTrue(first.supersedes(null))
        assertTrue(retry.supersedes(first))
        assertTrue(completion.supersedes(retry))
        assertFalse(first.supersedes(completion))
        assertFalse(retry.supersedes(completion))
        assertFalse(completion.supersedes(completion))
    }

    @Test
    fun duplicateSongFlushesPreviousOccurrenceAndPreviewKeepsFullResumePoint() {
        val tracker = PlaybackProgressTracker(flushIntervalMs = 60_000L)
        tracker.update(sample(0, "full"))
        tracker.update(sample(6, "full"))
        val full = requireNotNull(tracker.update(sample(0, "preview", preview = true)))
        assertEquals(6_000L, full.listenedDeltaMs)
        assertEquals(6_000L, full.positionMs)
        assertEquals(20_000L, full.durationMs)

        for (second in 1..20) {
            assertNull(tracker.update(sample(second, "preview", preview = true)))
        }
        val preview = requireNotNull(tracker.update(sample(0, "full-again")))
        assertEquals(20_000L, preview.listenedDeltaMs)
        assertEquals(20_000L, preview.sessionListenedMs)
        assertEquals(0L, preview.positionMs)
        assertEquals(0L, preview.durationMs)
        assertFalse(preview.completed)
    }

    @Test
    fun sameOccurrenceReopeningAsAPreviewDropsCachedCompletionEvidence() {
        val tracker = PlaybackProgressTracker(flushIntervalMs = 60_000L)
        tracker.update(sample(0, "same"))
        tracker.update(sample(15, "same"))
        val full = requireNotNull(tracker.update(sample(16, "same", preview = true)))
        assertFalse(full.completed)
        for (second in 17..20) tracker.update(sample(second, "same", preview = true))
        val preview = requireNotNull(tracker.finish(21_000L))
        assertFalse(preview.completed)
        assertEquals(0L, preview.durationMs)
        assertEquals(4_000L, preview.sessionListenedMs)
    }

    @Test
    fun finalServiceFlushRetainsGenerationAndCannotCountAnotherStart() {
        val sampler = PlaybackAnalyticsSampler()
        val generation = ListeningDataGeneration("original", "recent")
        assertNull(sampler.finish(sample(0, "song")))
        sampler.sample(sample(0, "song"), generation)
        sampler.sample(sample(2, "song"), generation)
        val batch = requireNotNull(sampler.finish(sample(4, "song")))
        assertEquals(4_000L, batch.progress?.listenedDeltaMs)
        assertNull(batch.playedMediaId)
        assertEquals(generation, batch.generation)
        assertFalse(generation.copy(statistics = "cleared").acceptsStatistics(batch.generation))
        assertNull(sampler.finish(sample(4, "song")))
    }

    private fun sample(second: Int, occurrence: String, preview: Boolean = false) =
        PlaybackProgressSample(
            mediaId = "same-track",
            positionMs = second * 1_000L,
            durationMs = 20_000L,
            isPlaying = true,
            elapsedRealtimeMs = second * 1_000L,
            wallClockMs = second * 1_000L,
            occurrence = occurrence,
            preview = preview,
        )
}
