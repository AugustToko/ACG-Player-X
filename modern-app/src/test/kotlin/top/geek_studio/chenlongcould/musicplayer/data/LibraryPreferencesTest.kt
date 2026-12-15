package top.geek_studio.chenlongcould.musicplayer.data

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.model.Song

class LibraryPreferencesTest {
    @Test fun multipleRulesIntersectWithoutChangingTheInput() {
        val songs = listOf(song(1, duration = 20 * MINUTE), song(2, duration = 30 * MINUTE), song(3, duration = 5 * MINUTE))
        val preferences = LibraryPreferences(favoritesOnly = true, minimumDurationMinutes = 10,
            maximumDurationMinutes = 25, listeningFilter = ListeningFilter.COMPLETED, folderQuery = "music")
        val result = applyLibraryPreferences(songs, preferences, setOf("1", "2"), mapOf("1" to PlaybackStats(completedCount = 1)), NOW)
        assertEquals(listOf(1L), result.map(Song::id))
        assertEquals(listOf(1L, 2L, 3L), songs.map(Song::id))
    }

    @Test fun durationBoundsAreInclusiveAndDoNotTreatUnknownDurationAsShort() {
        val songs = listOf(song(1, duration = 0), song(2, duration = 10 * MINUTE), song(3, duration = 20 * MINUTE))
        assertEquals(listOf(2L, 3L), filtered(songs, LibraryPreferences(minimumDurationMinutes = 10, maximumDurationMinutes = 20)))
        assertEquals(listOf(2L), filtered(songs, LibraryPreferences(maximumDurationMinutes = 10)))
        assertEquals(listOf(1L, 2L, 3L), filtered(songs, LibraryPreferences()))
    }

    @Test fun recentRuleExcludesMissingAndFutureTimestamps() {
        val songs = (1L..4L).map { song(it) }
        val stats = mapOf("2" to PlaybackStats(lastPlayedAtMs = NOW - DAY),
            "3" to PlaybackStats(lastPlayedAtMs = NOW + 1), "4" to PlaybackStats(lastPlayedAtMs = NOW - DAY - 1))
        val result = applyLibraryPreferences(songs, LibraryPreferences(playedWithinDays = 1), emptySet(), stats, NOW)
        assertEquals(listOf(2L), result.map(Song::id))
        assertTrue(applyLibraryPreferences(songs, LibraryPreferences(playedWithinDays = 7), emptySet(), emptyMap(), 0).isEmpty())
    }

    @Test fun defaultOrderPreservesSectionRankingAndExplicitSortIsDeterministic() {
        val songs = listOf(song(3, "Beta"), song(2, "alpha"), song(1, "Alpha"))
        assertEquals(listOf(3L, 2L, 1L), filtered(songs, LibraryPreferences()))
        assertEquals(listOf(1L, 2L, 3L), filtered(songs, LibraryPreferences(sortOrder = LibrarySortOrder.TITLE)))
    }

    @Test fun shortestSortPutsUnknownDurationsLast() {
        val songs = listOf(song(1, duration = 0), song(2, duration = 5 * MINUTE), song(3, duration = 2 * MINUTE))
        assertEquals(listOf(3L, 2L, 1L), filtered(songs, LibraryPreferences(sortOrder = LibrarySortOrder.SHORTEST)))
        assertEquals(listOf(2L, 3L, 1L), filtered(songs, LibraryPreferences(sortOrder = LibrarySortOrder.LONGEST)))
    }

    @Test fun corruptedStoredBoundsAreSafeAndResetKeepsTheChosenSort() {
        val rules = LibraryPreferences(sortOrder = LibrarySortOrder.NEWEST, favoritesOnly = true,
            minimumDurationMinutes = Int.MAX_VALUE, maximumDurationMinutes = 5,
            playedWithinDays = Int.MAX_VALUE, folderQuery = " x ".repeat(500)).normalized()
        assertEquals(1440, rules.minimumDurationMinutes)
        assertEquals(1440, rules.maximumDurationMinutes)
        assertEquals(3650, rules.playedWithinDays)
        assertEquals(200, rules.folderQuery.length)
        assertFalse(rules.withoutRules().hasRules)
        assertEquals(LibrarySortOrder.NEWEST, rules.withoutRules().sortOrder)
    }

    @Test fun unplayedDoesNotConfuseACompletedTrackWithAResumePosition() {
        val songs = listOf(song(1), song(2), song(3))
        val stats = mapOf("2" to PlaybackStats(playCount = 1, lastPositionMs = MINUTE, durationMs = 3 * MINUTE),
            "3" to PlaybackStats(playCount = 2, completedCount = 1))
        assertEquals(listOf(1L), applyLibraryPreferences(songs, LibraryPreferences(listeningFilter = ListeningFilter.UNPLAYED), emptySet(), stats, NOW).map(Song::id))
        assertEquals(listOf(2L), applyLibraryPreferences(songs, LibraryPreferences(listeningFilter = ListeningFilter.IN_PROGRESS), emptySet(), stats, NOW).map(Song::id))
    }

    @Test fun sortIsNotChangedByTheDeviceLocale() {
        val original = Locale.getDefault()
        try {
            val songs = listOf(song(1, "I"), song(2, "J"))
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(listOf(1L, 2L), filtered(songs, LibraryPreferences(sortOrder = LibrarySortOrder.TITLE)))
        } finally { Locale.setDefault(original) }
    }

    private fun filtered(songs: List<Song>, preferences: LibraryPreferences) =
        applyLibraryPreferences(songs, preferences, emptySet(), emptyMap(), NOW).map(Song::id)

    private fun song(id: Long, title: String = "Track $id", duration: Long = MINUTE) =
        Song(id, title, "Artist", "Album", duration, "content://media/external/audio/media/$id", null, "Music", "Music", displayName = "$title.mp3")

    companion object {
        private const val MINUTE = 60_000L
        private const val DAY = 24 * 60 * MINUTE
        private const val NOW = 100 * DAY
    }
}
