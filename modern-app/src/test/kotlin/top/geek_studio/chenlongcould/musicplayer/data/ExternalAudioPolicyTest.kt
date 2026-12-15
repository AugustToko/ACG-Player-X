package top.geek_studio.chenlongcould.musicplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalAudioPolicyTest {
    @Test
    fun exactMediaStoreRowsShareLibraryIds() {
        assertEquals(42L, externalAudioId("content://media/external/audio/media/42"))
        assertEquals(42L, externalAudioId("content://media/external_primary/audio/media/42"))
    }

    @Test
    fun arbitraryDocumentNumbersNeverAliasMediaStoreIds() {
        val document = "content://other.provider/document/42"
        val id = externalAudioId(document)
        assertEquals(stableDocumentSongId(document), id)
        assertTrue(id < 0L)
        assertNotEquals(id, externalAudioId("content://another.provider/document/42"))
        listOf(
            "content://media/internal/audio/media/42",
            "content://media/external/audio/media/42?other=true",
            "content://media/external/audio/media/0",
            "content://media/external/audio/media/9223372036854775808",
            "content://media/external/audio/media/42/albumart",
            "content://other.provider/external/audio/media/42",
        ).forEach { assertTrue(it, externalAudioId(it) < 0L) }
    }

    @Test
    fun acceptsAudioWhenOneSideIsMissingOrGeneric() {
        assertTrue(supportsExternalAudio("audio/mpeg", null))
        assertTrue(supportsExternalAudio(null, "audio/opus"))
        assertTrue(supportsExternalAudio("AUDIO/*", "audio/wav; rate=44100"))
        assertTrue(supportsExternalAudio("application/octet-stream", "audio/flac"))
        assertTrue(supportsExternalAudio("application/x-ogg", "application/ogg"))
        assertTrue(supportsExternalAudio("audio/vnd.wave", "audio/x-wav"))
    }

    @Test
    fun rejectsConflictingOrMissingMimeAndPlaylists() {
        assertFalse(supportsExternalAudio("audio/mpeg", "image/jpeg"))
        assertFalse(supportsExternalAudio("text/plain", "audio/flac"))
        assertFalse(supportsExternalAudio(null, "application/octet-stream"))
        assertFalse(supportsExternalAudio("audio/*", "audio/x-mpegurl"))
        assertFalse(supportsExternalAudio("audio/", null))
        assertFalse(supportsExternalAudio("audio/a/b", null))
        assertFalse(supportsExternalAudio(null, null))
    }

    @Test
    fun metadataIsBoundedAndDoesNotLeakControlCharacters() {
        assertNull(" \n\t".externalAudioText())
        assertNull(" <unknown> ".externalAudioText())
        assertEquals("歌名 Live", " 歌名\r\n\u202ELive ".externalAudioText())
        assertEquals(256, "a".repeat(1000).externalAudioText()?.length)
    }
}
