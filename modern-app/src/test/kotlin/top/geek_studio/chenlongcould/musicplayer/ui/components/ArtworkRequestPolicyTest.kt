package top.geek_studio.chenlongcould.musicplayer.ui.components

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class ArtworkRequestPolicyTest {
    @Test
    fun acceptsHttpsImagesWithoutUrlCredentials() {
        val url = "https://images.example.com/cover.jpg?size=300"
        assertEquals(url, httpsArtworkUrl(url))
        assertEquals("https://[::1]:8443/image", httpsArtworkUrl("https://[::1]:8443/image"))
    }

    @Test
    fun rejectsCleartextCredentialsAndInvalidUrls() {
        listOf(
            "http://example.com/cover.jpg", "file:///cover.jpg", "content://media/1",
            "https://user:secret@example.com/cover", "https:///cover", "https://example.com/#secret",
            "https://example.com:65536/cover", "https://example.com/" + "a".repeat(8192),
        ).forEach { assertNull(it, httpsArtworkUrl(it)) }
    }

    @Test
    fun veryWideAndTallImagesAreSampledByTheirLongestEdge() {
        assertEquals(32, artworkSampleSize(10_000, 100, 256))
        assertEquals(32, artworkSampleSize(100, 10_000, 256))
        assertEquals(4, artworkSampleSize(1024, 1024, 256))
        assertEquals(1, artworkSampleSize(64, 64, 256))
        assertNull(artworkSampleSize(0, 100, 256))
        assertNull(artworkSampleSize(20_000, 20_000, 256))
    }

    @Test
    fun exactByteLimitIsAcceptedAndOneExtraByteIsRejected() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(bytes, readArtworkBytes(ByteArrayInputStream(bytes), limit = 4))
        try {
            readArtworkBytes(ByteArrayInputStream(bytes + 5.toByte()), limit = 4)
            fail("Oversized artwork was accepted")
        } catch (_: IOException) {
            // Streaming enforcement must work even if the response does not advertise a size.
        }
    }

    @Test
    fun chunkedInputCannotBypassTheByteLimit() {
        val stream = object : InputStream() {
            override fun read(): Int = 1
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                bytes[offset] = 1
                return 1
            }
        }
        try {
            readArtworkBytes(stream, limit = 17)
            fail("Unbounded stream was accepted")
        } catch (_: IOException) {
            // A repeated short read is still subject to the cumulative cap.
        }
    }

    @Test
    fun expiredDeadlineRejectsBeforeReadingAnyInput() {
        val stream = object : InputStream() {
            override fun read(): Int = throw AssertionError("Expired request must not read")
        }
        try {
            readArtworkBytes(stream, deadlineNs = System.nanoTime() - 1L)
            fail("Expired artwork request was accepted")
        } catch (_: SocketTimeoutException) {
            // The deadline applies even before the server supplies its first byte.
        }
    }
}
