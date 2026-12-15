package top.geek_studio.chenlongcould.musicplayer.ui

import top.geek_studio.chenlongcould.musicplayer.data.PlaybackStats
import top.geek_studio.chenlongcould.musicplayer.data.applyLibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.isInProgress
import top.geek_studio.chenlongcould.musicplayer.data.resolveCompletedSongs
import top.geek_studio.chenlongcould.musicplayer.data.resolveInProgressSongs
import top.geek_studio.chenlongcould.musicplayer.data.resolveLongFormSongs
import top.geek_studio.chenlongcould.musicplayer.data.resolveMostPlayedSongs
import top.geek_studio.chenlongcould.musicplayer.data.resolveRecentSongs
import top.geek_studio.chenlongcould.musicplayer.data.resolveRecentlyAddedSongs
import top.geek_studio.chenlongcould.musicplayer.data.resolveRecentlyPlayedWithin
import top.geek_studio.chenlongcould.musicplayer.data.resolveUnplayedSongs
import top.geek_studio.chenlongcould.musicplayer.data.saturatingAdd
import top.geek_studio.chenlongcould.musicplayer.model.Song

internal fun deriveLibraryState(
    library: List<Song>,
    current: MainUiState,
    nowMs: Long,
): MainUiState {
    val sectionSongs =
        when (current.section) {
            LibrarySection.FAVORITES ->
                library.filter { it.id.toString() in current.favoriteMediaIds }

            LibrarySection.RECENT ->
                resolveRecentSongs(
                    songs = library,
                    recentMediaIds = current.recentMediaIds,
                )

            LibrarySection.RECENT_WEEK ->
                resolveRecentlyPlayedWithin(
                    songs = library,
                    playbackStats = current.playbackStats,
                    nowMs = nowMs,
                )

            LibrarySection.RECENTLY_ADDED ->
                resolveRecentlyAddedSongs(library)

            LibrarySection.MOST_PLAYED ->
                resolveMostPlayedSongs(
                    songs = library,
                    playbackStats = current.playbackStats,
                )

            LibrarySection.IN_PROGRESS ->
                resolveInProgressSongs(
                    songs = library,
                    playbackStats = current.playbackStats,
                )

            LibrarySection.COMPLETED ->
                resolveCompletedSongs(
                    songs = library,
                    playbackStats = current.playbackStats,
                )

            LibrarySection.LONG_FORM ->
                resolveLongFormSongs(library)

            LibrarySection.UNPLAYED ->
                resolveUnplayedSongs(
                    songs = library,
                    playbackStats = current.playbackStats,
                )

            else ->
                when (val filter = current.activeFilter) {
                    null -> library
                    else ->
                        library.filter { song ->
                            when (filter.type) {
                                CollectionType.ALBUM -> song.album == filter.value
                                CollectionType.ARTIST -> song.artist == filter.value
                                CollectionType.FOLDER -> song.folderPath == filter.value
                            }
                        }
                }
        }
    val visibleSongs = applyLibraryPreferences(
        songs = filterSongs(sectionSongs, current.query),
        preferences = current.libraryPreferences,
        favoriteMediaIds = current.favoriteMediaIds,
        playbackStats = current.playbackStats,
        nowMs = nowMs,
    )
    val availableStats =
        library.mapNotNull { song ->
            current.playbackStats[song.id.toString()]
        }
    val playedSongCount = availableStats.count { it.playCount > 0 }
    val totalPlayCount = availableStats.sumOf { it.playCount.toLong() }
    val completedSongCount = availableStats.count { it.completedCount > 0 }
    val totalCompletedCount = availableStats.sumOf { it.completedCount.toLong() }
    val inProgressSongCount = availableStats.count(PlaybackStats::isInProgress)
    val totalListenTimeMs =
        availableStats.fold(0L) { total, stats ->
            saturatingAdd(total, stats.totalListenTimeMs)
        }

    return current.copy(
        songs = visibleSongs,
        librarySongs = library,
        totalSongCount = library.size,
        playedSongCount = playedSongCount,
        unplayedSongCount = (library.size - playedSongCount).coerceAtLeast(0),
        inProgressSongCount = inProgressSongCount,
        completedSongCount = completedSongCount,
        totalPlayCount = totalPlayCount,
        totalCompletedCount = totalCompletedCount,
        totalListenTimeMs = totalListenTimeMs,
    )
}
