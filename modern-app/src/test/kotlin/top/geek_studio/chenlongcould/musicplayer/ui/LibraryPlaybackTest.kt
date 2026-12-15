package top.geek_studio.chenlongcould.musicplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.ListeningFilter
import top.geek_studio.chenlongcould.musicplayer.data.PlaybackStats
import top.geek_studio.chenlongcould.musicplayer.model.Song

class LibraryPlaybackTest {
    private val song = Song(7L, "Music", "Artist", "Album", 120_000L, "content://music/7", null, "", "")
    private val stats = PlaybackStats(lastPositionMs = 45_000L, durationMs = 120_000L)
    private val state = MainUiState(section = LibrarySection.IN_PROGRESS, playbackStats = mapOf("7" to stats))

    @Test fun resumesOnlyInContinueListeningSectionOrFilter() {
        assertEquals(45_000L, state.libraryStartPositionMs(song))
        val favorites = state.copy(section = LibrarySection.FAVORITES)
        assertEquals(0L, favorites.libraryStartPositionMs(song))
        val filtered = favorites.copy(libraryPreferences = LibraryPreferences(listeningFilter = ListeningFilter.IN_PROGRESS))
        assertEquals(45_000L, filtered.libraryStartPositionMs(song))
    }

    @Test fun ignoresOtherTracksAndPositionsOutsideTheInProgressWindow() {
        assertEquals(0L, state.libraryStartPositionMs(song.copy(id = 8L)))
        for (position in listOf(-1L, 0L, 14_999L, 108_000L, Long.MAX_VALUE)) {
            val updated = state.copy(playbackStats = mapOf("7" to stats.copy(lastPositionMs = position)))
            assertEquals(0L, updated.libraryStartPositionMs(song))
        }
    }

    @Test fun usesStoredDurationWhenUnknownAndRestartsIfTheFileIsNowTooShort() {
        assertEquals(45_000L, state.libraryStartPositionMs(song.copy(durationMs = 0L)))
        assertEquals(0L, state.libraryStartPositionMs(song.copy(durationMs = 45_000L)))
        assertEquals(0L, state.libraryStartPositionMs(song.copy(durationMs = 30_000L)))
    }
}
