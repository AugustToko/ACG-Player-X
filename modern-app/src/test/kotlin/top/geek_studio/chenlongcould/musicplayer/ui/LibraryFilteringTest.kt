package top.geek_studio.chenlongcould.musicplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.model.Song

class LibraryFilteringTest {
    private val songs =
        listOf(
            song(1, "Brave Shine", "Aimer", "DAWN", "Anime"),
            song(2, "青鸟", "生物股长", "My Song Your Song", "Naruto"),
            song(3, "Again", "YUI", "HOLIDAYS IN THE SUN", "Fullmetal Alchemist"),
        )

    @Test
    fun blankQueryReturnsWholeLibrary() {
        assertEquals(songs, filterSongs(songs, "  "))
    }

    @Test
    fun queryMatchesMetadataAndFolderIgnoringCase() {
        assertEquals(listOf(songs[0]), filterSongs(songs, "aimer"))
        assertEquals(listOf(songs[1]), filterSongs(songs, "青鸟"))
        assertEquals(listOf(songs[2]), filterSongs(songs, "holidays"))
        assertEquals(listOf(songs[2]), filterSongs(songs, "fullmetal"))
    }

    @Test
    fun queryMatchesDisplayFilenameWhenTagsUseADifferentTitle() {
        val track = songs.first().copy(displayName = "Fate_Stay_Night_OP.FLAC")
        assertEquals(listOf(track), filterSongs(listOf(track), "fate_stay"))
    }

    private fun song(
        id: Long,
        title: String,
        artist: String,
        album: String,
        folder: String,
    ) = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = 180_000L,
        contentUri = "content://test/$id",
        albumArtUri = null,
        folderName = folder,
        folderPath = "Music/$folder",
    )
}
