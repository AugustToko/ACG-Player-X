package top.geek_studio.chenlongcould.musicplayer.ui

import top.geek_studio.chenlongcould.musicplayer.data.ListeningFilter
import top.geek_studio.chenlongcould.musicplayer.data.isInProgress
import top.geek_studio.chenlongcould.musicplayer.model.Song

internal fun MainUiState.libraryStartPositionMs(song: Song): Long {
    if (section != LibrarySection.IN_PROGRESS && libraryPreferences.listeningFilter != ListeningFilter.IN_PROGRESS) {
        return 0L
    }
    val stats = playbackStats[song.id.toString()] ?: return 0L
    if (!stats.isInProgress()) return 0L
    // A newly indexed, shorter file must not immediately skip to the next item.
    val durationMs = song.durationMs.takeIf { it > 0L } ?: stats.durationMs
    return stats.lastPositionMs.takeIf { it in 1L until durationMs } ?: 0L
}
