package top.geek_studio.chenlongcould.musicplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.data.AuthorizedFolder
import top.geek_studio.chenlongcould.musicplayer.data.UserPlaylist
import top.geek_studio.chenlongcould.musicplayer.model.Song

class PlaylistCleanupTest {
    private val folder = AuthorizedFolder("content://music/tree/1", "Music", true)
    private val playlist = UserPlaylist("abc", "Mixed", listOf("1", "-2"), 1L, 2L)
    private val complete = MainUiState(
        permissionChecked = true,
        hasAudioPermission = true,
        authorizedFolders = listOf(folder),
        libraryScanComplete = true,
    )

    @Test
    fun incompleteScansAndMissingPermissionsNeverEnableCleanup() {
        val unsafe = listOf(
            complete.copy(permissionChecked = false),
            complete.copy(hasAudioPermission = false, authorizedFolders = emptyList()),
            complete.copy(isManagingAuthorizedFolders = true),
            complete.copy(isLoading = true),
            complete.copy(libraryScanComplete = false),
            complete.copy(errorMessage = "scan failed"),
            complete.copy(libraryWarnings = listOf("partial")),
            complete.copy(authorizedFolderError = "denied"),
            complete.copy(authorizedFolders = listOf(folder, folder.copy(uriString = "other", isAvailable = false))),
        )
        for (state in unsafe) assertNotNull(state.playlistCleanupBlockedReason(playlist))
        assertNull(complete.playlistCleanupBlockedReason(playlist))
    }

    @Test
    fun accessToOneSourceCannotAuthorizeCleanupOfTheOther() {
        val onlyMediaStore = complete.copy(authorizedFolders = emptyList())
        val onlyDocuments = complete.copy(hasAudioPermission = false)
        assertNotNull(onlyMediaStore.playlistCleanupBlockedReason(playlist))
        assertNotNull(onlyDocuments.playlistCleanupBlockedReason(playlist))
        assertNull(onlyMediaStore.playlistCleanupBlockedReason(playlist.copy(mediaIds = listOf("1"))))
        assertNull(onlyDocuments.playlistCleanupBlockedReason(playlist.copy(mediaIds = listOf("-2"))))
    }

    @Test
    fun sameMissingCountDoesNotMeanTheUserReviewedTheSameSongs() {
        val song = Song(1L, "One", "Artist", "Album", 0L, "content://music/1", null, "", "")
        val before = missingPlaylistIds(playlist.mediaIds, listOf(song))
        val after = missingPlaylistIds(playlist.mediaIds, listOf(song.copy(id = -2L)))
        assertEquals(setOf("-2"), before)
        assertEquals(setOf("1"), after)
        assertNotEquals(before, after)
    }
}
