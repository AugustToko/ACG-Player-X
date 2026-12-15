package top.geek_studio.chenlongcould.musicplayer.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceModelsTest {
    private val firstSource = "08a3ae63-1998-4d66-9f28-fb22d588efef"
    private val secondSource = "4d487cc8-b6a5-469e-a00c-034176a83131"

    @Test
    fun providerAndLocalIdsCannotCollide() {
        val first = SourceLocator(firstSource, "123")
        val second = SourceLocator(secondSource, "123")
        assertNotEquals(first.uri, second.uri)
        assertNotEquals(first.mediaId, second.mediaId)
        assertNotEquals("123", first.mediaId)
        assertEquals(first, SourceLocator.parse(first.uri))
    }

    @Test
    fun reservedCharactersAndUnicodeRoundTripWithoutChangingIdentity() {
        listOf("a/b", "a+b", "a b", "a?b#c&d=e", "中文 🎧", "a%2Fb", "a:b").forEach { trackId ->
            val locator = SourceLocator(firstSource, trackId)
            assertEquals(locator, SourceLocator.parse(locator.uri))
            assertEquals("source:$firstSource:$trackId", locator.mediaId)
        }
        assertNotEquals(SourceLocator(firstSource, "a/b").uri, SourceLocator(firstSource, "a%2Fb").uri)
    }

    @Test
    fun locatorRejectsUriAuthorityAndParameterInjection() {
        listOf(
            "https://$firstSource/123",
            "acg-source://user@$firstSource/123",
            "acg-source://$firstSource:443/123",
            "acg-source://$firstSource:/123",
            "acg-source://$firstSource/123?source=other",
            "acg-source://$firstSource/123#other",
            "acg-source://$firstSource/a/b",
            "acg-source://$firstSource/",
            "acg-source://not-a-uuid/123",
        ).forEach { assertNull(it, SourceLocator.parse(it)) }
    }

    @Test
    fun locatorRejectsMalformedOrNoncanonicalEncodings() {
        listOf("%", "%GG", "%FF", "%C0%AF", "%ED%A0%80", "%00", "%0A", "a+b", "%31").forEach {
            assertNull(it, SourceLocator.parse("acg-source://$firstSource/$it"))
        }
    }

    @Test
    fun idsAreBoundedAndCannotContainControlsOrBrokenUnicode() {
        listOf("", "  ", " id", "id ", "a\u0000b", "a\u007fb", "a\uD800b", "a\uDC00b", "x".repeat(257)).forEach {
            assertFalse(it, isTrackId(it))
        }
        assertTrue(isTrackId("x".repeat(256)))
        assertTrue(isTrackId("𝄞音乐"))
    }

    @Test
    fun sourceValidationTrimsDisplayFieldsButPreservesReverseProxyPath() {
        val source = validateSource(
            MusicSource(firstSource, "  家庭音乐  ", SourceType.NETEASE, "  https://example.org/music/api/  "),
        )
        assertEquals("家庭音乐", source.name)
        assertEquals("https://example.org/music/api/", source.baseUrl)
    }

    @Test
    fun requestParametersCannotEscapeTheirValuesOrDropPathPrefix() {
        val source = MusicSource(firstSource, "Test", SourceType.NETEASE, "https://example.org/music/api/")
        val uri = sourceEndpoint(source, "cloudsearch", linkedMapOf("keywords" to "a&limit=999/青鸟", "limit" to "30"))
        assertEquals("/music/api/cloudsearch", uri.path)
        assertEquals("keywords=a%26limit%3D999%2F%E9%9D%92%E9%B8%9F&limit=30", uri.rawQuery)
    }

    @Test
    fun configRejectsEmbeddedCredentialsAndQueryTokens() {
        listOf(
            "http://example.org/api",
            "https://user:secret@example.org/api",
            "https://example.org/api?cookie=secret",
            "https://example.org/api#fragment",
            "file:///data/catalog.json",
            "https://example.org:0/api",
            "https://example.org:65536/api",
            "https:///api",
        ).forEach { url ->
            assertThrows(SourceException::class.java) {
                validateSource(MusicSource(firstSource, "Test", SourceType.NETEASE, url))
            }
        }
    }

    @Test
    fun transportAllowsSignedHttpsMediaButRejectsCleartextRedirects() {
        val signed = "https://media.example.org/song.mp3?expires=123&signature=abc%2Bdef"
        assertEquals(signed, requireHttpsUri(signed).toASCIIString())
        assertThrows(SourceException::class.java) { requireHttpsUri("http://media.example.org/song.mp3") }
        assertThrows(SourceException::class.java) { requireHttpsUri("https://user:pw@media.example.org/song.mp3") }
    }

    @Test
    fun urlLimitAlsoAppliesAfterUnicodePercentEncoding() {
        assertThrows(SourceException::class.java) {
            validateSource(MusicSource(firstSource, "Test", SourceType.JSON_CATALOG, "https://example.org/" + "乐".repeat(1_000)))
        }
    }

    @Test
    fun onlyKnownNeteaseCdnHostsCanUpgradeFromHttp() {
        assertEquals(
            "https://m701.music.126.net/path/song.mp3?token=abc",
            neteaseHttpsUrl("http://m701.music.126.net/path/song.mp3?token=abc"),
        )
        assertEquals("https://p1.music.126.net/art.jpg", neteaseHttpsUrl("http://p1.music.126.net/art.jpg"))
        listOf(
            "http://example.org/song.mp3",
            "http://music.126.net.attacker.example/song.mp3",
            "http://evilmusic.126.net/song.mp3",
            "http://user:pw@m1.music.126.net/song.mp3",
            "http://m1.music.126.net:80/song.mp3",
        ).forEach { assertThrows(SourceException::class.java) { neteaseHttpsUrl(it) } }
    }
}
