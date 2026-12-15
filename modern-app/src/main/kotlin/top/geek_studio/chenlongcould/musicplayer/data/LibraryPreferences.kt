package top.geek_studio.chenlongcould.musicplayer.data

import java.util.Locale
import top.geek_studio.chenlongcould.musicplayer.model.Song

enum class LibrarySortOrder {
    DEFAULT, TITLE, ARTIST, ALBUM, SHORTEST, LONGEST, NEWEST,
}

enum class ListeningFilter {
    ALL, UNPLAYED, IN_PROGRESS, COMPLETED,
}

/** User rules are an intersection with the selected library section, never a new media identity. */
data class LibraryPreferences(
    val sortOrder: LibrarySortOrder = LibrarySortOrder.DEFAULT,
    val favoritesOnly: Boolean = false,
    val listeningFilter: ListeningFilter = ListeningFilter.ALL,
    val minimumDurationMinutes: Int = 0,
    val maximumDurationMinutes: Int = 0,
    val playedWithinDays: Int = 0,
    val folderQuery: String = "",
) {
    val hasRules: Boolean
        get() = favoritesOnly || listeningFilter != ListeningFilter.ALL ||
            minimumDurationMinutes > 0 || maximumDurationMinutes > 0 ||
            playedWithinDays > 0 || folderQuery.isNotBlank()

    fun normalized(): LibraryPreferences {
        val minimum = minimumDurationMinutes.coerceIn(0, MAX_DURATION_MINUTES)
        val maximum = maximumDurationMinutes.coerceIn(0, MAX_DURATION_MINUTES)
        return copy(
            minimumDurationMinutes = minimum,
            maximumDurationMinutes = if (maximum == 0) 0 else maximum.coerceAtLeast(minimum),
            playedWithinDays = playedWithinDays.coerceIn(0, MAX_WINDOW_DAYS),
            folderQuery = folderQuery.trim().take(MAX_FOLDER_QUERY_LENGTH),
        )
    }

    fun withoutRules(): LibraryPreferences = LibraryPreferences(sortOrder = sortOrder)

    companion object {
        const val MAX_DURATION_MINUTES = 24 * 60
        const val MAX_WINDOW_DAYS = 3650
        const val MAX_FOLDER_QUERY_LENGTH = 200
    }
}

internal fun applyLibraryPreferences(
    songs: List<Song>,
    preferences: LibraryPreferences,
    favoriteMediaIds: Set<String>,
    playbackStats: Map<String, PlaybackStats>,
    nowMs: Long,
): List<Song> {
    val rules = preferences.normalized()
    val now = nowMs.coerceAtLeast(0L)
    val cutoff = (now - rules.playedWithinDays * MILLIS_PER_DAY).coerceAtLeast(0L)
    val filtered = if (!rules.hasRules) songs else songs.filter { song ->
        val mediaId = song.id.toString()
        val stats = playbackStats[mediaId]
        val durationKnown = song.durationMs > 0L
        (!rules.favoritesOnly || mediaId in favoriteMediaIds) &&
            (rules.minimumDurationMinutes == 0 ||
                durationKnown && song.durationMs >= rules.minimumDurationMinutes * MILLIS_PER_MINUTE) &&
            (rules.maximumDurationMinutes == 0 ||
                durationKnown && song.durationMs <= rules.maximumDurationMinutes * MILLIS_PER_MINUTE) &&
            (rules.playedWithinDays == 0 ||
                stats != null && stats.lastPlayedAtMs > 0L && stats.lastPlayedAtMs in cutoff..now) &&
            (rules.folderQuery.isEmpty() ||
                song.folderName.contains(rules.folderQuery, ignoreCase = true) ||
                displayMusicFolderPath(song.folderPath).contains(rules.folderQuery, ignoreCase = true)) &&
            when (rules.listeningFilter) {
                ListeningFilter.ALL -> true
                ListeningFilter.UNPLAYED -> (stats?.playCount ?: 0) == 0
                ListeningFilter.IN_PROGRESS -> stats?.isInProgress() == true
                ListeningFilter.COMPLETED -> (stats?.completedCount ?: 0) > 0
            }
    }
    val titleOrder = compareBy<Song> { it.title.lowercase(Locale.ROOT) }.thenBy(Song::id)
    return when (rules.sortOrder) {
        LibrarySortOrder.DEFAULT -> filtered
        LibrarySortOrder.TITLE -> filtered.sortedWith(titleOrder)
        LibrarySortOrder.ARTIST -> filtered.sortedWith(
            compareBy<Song> { it.artist.lowercase(Locale.ROOT) }.then(titleOrder),
        )
        LibrarySortOrder.ALBUM -> filtered.sortedWith(
            compareBy<Song> { it.album.lowercase(Locale.ROOT) }.then(titleOrder),
        )
        LibrarySortOrder.SHORTEST -> filtered.sortedWith(
            compareBy<Song> { it.durationMs.takeIf { duration -> duration > 0L } ?: Long.MAX_VALUE }
                .then(titleOrder),
        )
        LibrarySortOrder.LONGEST -> filtered.sortedWith(
            compareByDescending<Song> { it.durationMs.coerceAtLeast(0L) }.then(titleOrder),
        )
        LibrarySortOrder.NEWEST -> filtered.sortedWith(
            compareByDescending<Song> { it.dateAddedMs.coerceAtLeast(0L) }.then(titleOrder),
        )
    }
}

private const val MILLIS_PER_MINUTE = 60_000L
private const val MILLIS_PER_DAY = 24L * 60L * MILLIS_PER_MINUTE
