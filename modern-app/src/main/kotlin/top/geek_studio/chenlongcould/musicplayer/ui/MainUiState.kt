package top.geek_studio.chenlongcould.musicplayer.ui

import top.geek_studio.chenlongcould.musicplayer.data.AuthorizedFolder
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.PlaybackStats
import top.geek_studio.chenlongcould.musicplayer.data.ThemeMode
import top.geek_studio.chenlongcould.musicplayer.lyrics.LyricsUiState
import top.geek_studio.chenlongcould.musicplayer.model.Song
import top.geek_studio.chenlongcould.musicplayer.playback.PlaybackUiState

enum class AppDestination {
    LIBRARY,
    SOURCES,
    NOW_PLAYING,
    SETTINGS,
}

enum class LibrarySection {
    SONGS,
    FAVORITES,
    RECENT,
    RECENT_WEEK,
    RECENTLY_ADDED,
    MOST_PLAYED,
    IN_PROGRESS,
    COMPLETED,
    LONG_FORM,
    UNPLAYED,
    ALBUMS,
    ARTISTS,
    FOLDERS,
}

enum class CollectionType {
    ALBUM,
    ARTIST,
    FOLDER,
}

data class CollectionFilter(
    val type: CollectionType,
    val value: String,
    val label: String = value,
)

data class MainUiState(
    val destination: AppDestination = AppDestination.LIBRARY,
    val songs: List<Song> = emptyList(),
    val librarySongs: List<Song> = emptyList(),
    val libraryScanComplete: Boolean = false,
    val libraryPreferences: LibraryPreferences = LibraryPreferences(),
    val libraryPreferencesReady: Boolean = false,
    val actionError: String? = null,
    val externalAudioLaunch: Long = 0L,
    val totalSongCount: Int = 0,
    val mediaStoreSongCount: Int = 0,
    val authorizedFolderSongCount: Int = 0,
    val favoriteMediaIds: Set<String> = emptySet(),
    val recentMediaIds: List<String> = emptyList(),
    val playbackStats: Map<String, PlaybackStats> = emptyMap(),
    val playedSongCount: Int = 0,
    val unplayedSongCount: Int = 0,
    val inProgressSongCount: Int = 0,
    val completedSongCount: Int = 0,
    val totalPlayCount: Long = 0L,
    val totalCompletedCount: Long = 0L,
    val totalListenTimeMs: Long = 0L,
    val query: String = "",
    val section: LibrarySection = LibrarySection.SONGS,
    val activeFilter: CollectionFilter? = null,
    val permissionChecked: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val authorizedFolders: List<AuthorizedFolder> = emptyList(),
    val libraryWarnings: List<String> = emptyList(),
    val authorizedFolderError: String? = null,
    val isManagingAuthorizedFolders: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val playback: PlaybackUiState = PlaybackUiState(),
    val lyrics: LyricsUiState = LyricsUiState(),
) {
    val hasAuthorizedFolderAccess: Boolean
        get() = authorizedFolders.any(AuthorizedFolder::isAvailable)

    val hasLibraryAccess: Boolean
        get() = hasAudioPermission || hasAuthorizedFolderAccess
}
