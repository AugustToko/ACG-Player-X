package top.geek_studio.chenlongcould.musicplayer.ui

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MainNavigationStateTest {
    @Test fun roundTripRestoresNavigationButRequiresFreshPermissionsAndMedia() {
        val handle = SavedStateHandle()
        saveMainNavigation(handle, MainUiState(destination = AppDestination.NOW_PLAYING,
            section = LibrarySection.SONGS, query = "声音", activeFilter = CollectionFilter(CollectionType.ARTIST, "歌手"),
            hasAudioPermission = true, permissionChecked = true, externalAudioLaunch = 12L))
        val state = restoreMainNavigation(handle)
        assertEquals(AppDestination.NOW_PLAYING, state.destination)
        assertEquals("声音", state.query)
        assertEquals(CollectionFilter(CollectionType.ARTIST, "歌手"), state.activeFilter)
        assertEquals(12L, state.externalAudioLaunch)
        assertFalse(state.permissionChecked)
        assertFalse(state.hasAudioPermission)
        assertNull(state.playback.mediaId)
    }

    @Test fun obsoleteRoutesAndOversizedQueriesFallBackSafely() {
        val state = restoreMainNavigation(SavedStateHandle(mapOf(
            "navigation.destination" to "REMOVED_SCREEN", "navigation.section" to "OLD_SECTION",
            "navigation.query" to "x".repeat(5000), "navigation.filter.type" to "UNKNOWN",
        )))
        assertEquals(AppDestination.LIBRARY, state.destination)
        assertEquals(LibrarySection.SONGS, state.section)
        assertEquals(MAX_SAVED_QUERY_LENGTH, state.query.length)
        assertNull(state.activeFilter)
    }
}
