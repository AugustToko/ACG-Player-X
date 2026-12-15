package top.geek_studio.chenlongcould.musicplayer.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SourcePlaylistModelsTest {
    @Test
    fun numericIdsAndFullLinksKeepTheExactDecimalIdentity() {
        val id = "12345678901234567890"
        for (input in listOf(
            "  $id  ",
            "https://music.163.com/playlist?id=$id",
            "http://music.163.com/#/playlist?id=$id&userid=100",
            "分享歌单：“HTTPS://Y.MUSIC.163.COM/m/playlist?userid=100&id=$id”。",
            "https://m.music.163.com/playlist?id=$id，",
        )) {
            assertEquals(input, id, parseNeteasePlaylistId(input))
        }
        assertEquals("123", parseNeteasePlaylistId("https://music.163.com/playlist?%69d=%31%32%33"))
    }

    @Test
    fun ambiguousLinksWrongRoutesAndShortLinksAreNotImported() {
        val link = "https://music.163.com/playlist?id=1"
        for (input in listOf(
            "0", "01", "-1", "١", "1".repeat(21),
            "$link&id=1", "$link&%69d=2", "$link $link", "$link&x=2，$link",
            "$link#/playlist?id=2", "$link#other", "$link%20", "$link%ZZ",
            "https://music.163.com/song?id=1", "https://163cn.tv/playlist?id=1",
            "https://music.163.com.example/playlist?id=1", "https://user@music.163.com/playlist?id=1",
            "https://music.163.com:443/playlist?id=1", "https://music.163.com:/playlist?id=1",
            "https://music.163.com/playlist?userid=1", "x".repeat(4096) + link,
        )) {
            val failure = assertThrows(input, SourceException::class.java) { parseNeteasePlaylistId(input) }
            assertEquals(SourceErrorKind.CONFIGURATION, failure.kind)
        }
    }
}
