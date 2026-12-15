package top.geek_studio.chenlongcould.musicplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.PlaybackStats
import top.geek_studio.chenlongcould.musicplayer.model.Song

class LibraryQueryTest {
    private val songs = listOf(song(1, "Alpha", "A"), song(2, "Beta", "B"), song(3, "Gamma", "A"))

    @Test fun searchResultsNeverReplaceTheFullPlaylistResolutionLibrary() {
        val state = deriveLibraryState(songs, MainUiState(query = "Beta"), 1000)
        assertEquals(listOf(2L), state.songs.map(Song::id))
        assertEquals(listOf(1L, 2L, 3L), state.librarySongs.map(Song::id))
        assertEquals(3, state.totalSongCount)
    }

    @Test fun summaryCountsAreIndependentOfTheCurrentSearch() {
        val state = deriveLibraryState(songs, MainUiState(query = "missing",
            playbackStats = mapOf("1" to PlaybackStats(playCount = 2, totalListenTimeMs = 45_000))), 1000)
        assertEquals(emptyList<Song>(), state.songs)
        assertEquals(2L, state.totalPlayCount)
        assertEquals(45_000L, state.totalListenTimeMs)
        assertEquals(1, state.playedSongCount)
    }

    @Test fun rulesDoNotBroadenTheSelectedCollection() {
        val state = deriveLibraryState(songs, MainUiState(activeFilter = CollectionFilter(CollectionType.ALBUM, "A"),
            favoriteMediaIds = setOf("2", "3"), libraryPreferences = LibraryPreferences(favoritesOnly = true)), 1000)
        assertEquals(listOf(3L), state.songs.map(Song::id))
    }

    @Test fun defaultSortKeepsRecentlyPlayedOrder() {
        val state = deriveLibraryState(songs, MainUiState(section = LibrarySection.RECENT, recentMediaIds = listOf("3", "1")), 1000)
        assertEquals(listOf(3L, 1L), state.songs.map(Song::id))
    }

    private fun song(id: Long, title: String, album: String) =
        Song(id, title, "Artist", album, 120_000, "content://media/external/audio/media/$id", null, "Music", "Music")
}
