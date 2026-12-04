package top.geek_studio.chenlongcould.musicplayer.sources

import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceRepositoryNeteaseInstrumentedTest {
    private val source = MusicSource(name = "兼容服务", type = SourceType.NETEASE, baseUrl = "https://bridge.invalid/music-api/")

    @Test
    fun searchLyricsAndPlaybackUseConfiguredPrefixAndRenewSignedUrls() = runBlocking {
        val query = "青鸟 & A+B"
        val lyrics = "[00:03.00]青鸟"
        var resolutions = 0
        withRepository({ uri ->
            when (uri.path) {
                "/music-api/cloudsearch" -> {
                    assertEquals(query, uri.getQueryParameter("keywords"))
                    assertEquals("1", uri.getQueryParameter("type"))
                    assertEquals("1", uri.getQueryParameter("offset"))
                    assertEquals("1", uri.getQueryParameter("limit"))
                    JSONObject("""{"code":200,"result":{"songCount":3,"songs":[
                        {"id":42,"name":"青鸟","dt":90000,"ar":[{"name":"甲"},{"name":"乙"}],"al":{"name":"云"}}
                    ]}}""")
                }
                "/music-api/song/url/v1" -> {
                    assertEquals("42", uri.getQueryParameter("id"))
                    assertEquals("standard", uri.getQueryParameter("level"))
                    assertEquals("false", uri.getQueryParameter("unblock"))
                    resolutions++
                    val trial = if (resolutions == 1) """{"start":0,"end":30}""" else "null"
                    JSONObject("""{"code":200,"data":[
                        {"id":99,"code":200,"url":"https://audio.invalid/wrong.mp3"},
                        {"id":42,"code":200,"url":"https://audio.invalid/42?ticket=$resolutions","freeTrialInfo":$trial}
                    ]}""")
                }
                "/music-api/lyric" -> {
                    assertEquals("42", uri.getQueryParameter("id"))
                    JSONObject().put("code", 200).put("lrc", JSONObject().put("lyric", lyrics))
                }
                else -> error("Unexpected service path: ${uri.path}")
            }
        }) { repository ->
            val page = repository.search(source.id, query, offset = 1, limit = 1)
            val track = page.tracks.single()
            assertTrue(page.hasMore)
            assertEquals(SourceTrack(source.id, "42", "青鸟", "甲 / 乙", "云", 90_000L), track)
            assertEquals(lyrics, repository.lyrics(track.sourceId, track.id))
            assertEquals(
                ResolvedSourceTrack("https://audio.invalid/42?ticket=1", isPreview = true),
                repository.resolve(track.sourceId, track.id),
            )
            assertEquals(
                ResolvedSourceTrack("https://audio.invalid/42?ticket=2", isPreview = false),
                repository.resolve(track.sourceId, track.id),
            )
        }
    }

    @Test
    fun missingOrRestrictedSongsAndDisabledSourcesStayUnavailable() = runBlocking {
        var requests = 0
        withRepository({ uri ->
            requests++
            when (uri.path) {
                "/music-api/song/url/v1" -> when (uri.getQueryParameter("id")) {
                    "42" -> JSONObject("""{"code":200,"data":[{"id":99,"code":200,"url":"https://audio.invalid/other"}]}""")
                    "43" -> JSONObject("""{"code":200,"data":[{"id":43,"code":403,"url":"https://audio.invalid/denied"}]}""")
                    "44" -> JSONObject("""{"code":200,"data":[{"id":44,"code":200,"url":null}]}""")
                    else -> error("Unexpected song ID")
                }
                "/music-api/lyric" -> JSONObject("""{"code":200,"nolyric":true}""")
                "/music-api/cloudsearch" -> JSONObject("""{"code":301}""")
                else -> error("Unexpected service path: ${uri.path}")
            }
        }) { repository ->
            assertFailure(SourceErrorKind.UNAVAILABLE) { repository.resolve(source.id, "42") }
            assertFailure(SourceErrorKind.UNAVAILABLE) { repository.resolve(source.id, "43") }
            assertFailure(SourceErrorKind.UNAVAILABLE) { repository.resolve(source.id, "44") }
            assertFailure(SourceErrorKind.PROTOCOL) { repository.search(source.id, "登录") }
            assertNull(repository.lyrics(source.id, "42"))
            assertEquals(5, requests)

            repository.setEnabled(source.id, false)
            assertFailure(SourceErrorKind.DISABLED) { repository.search(source.id, "青鸟") }
            assertFailure(SourceErrorKind.DISABLED) { repository.resolve(source.id, "42") }
            assertFailure(SourceErrorKind.DISABLED) { repository.lyrics(source.id, "42") }
            assertEquals(5, requests)
        }
    }

    private suspend fun assertFailure(kind: SourceErrorKind, action: suspend () -> Unit) {
        val failure = try {
            action()
            throw AssertionError("Expected a source failure of kind $kind")
        } catch (error: SourceException) {
            error
        }
        assertEquals(kind, failure.kind)
    }

    private suspend fun withRepository(respond: (Uri) -> JSONObject, block: suspend (SourceRepository) -> Unit) {
        val parent = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File(parent, "netease-${UUID.randomUUID()}.preferences_pb")
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
        try {
            val repository = SourceRepository(store) { endpoint ->
                assertEquals("https", endpoint.scheme)
                assertEquals("bridge.invalid", endpoint.host)
                respond(Uri.parse(endpoint.toASCIIString()))
            }
            repository.save(source)
            block(repository)
        } finally {
            job.cancelAndJoin()
            file.delete()
        }
    }
}
