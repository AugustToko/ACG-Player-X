package top.geek_studio.chenlongcould.musicplayer.sources

import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun mismatchedResultsFailProtocolWhileRestrictedSongsStayUnavailable() = runBlocking {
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
            assertFailure(SourceErrorKind.PROTOCOL) { repository.resolve(source.id, "42") }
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

    @Test
    fun frozenPlaylistConsumesMissingPageAndRestoresOrderDuplicatesAndUnavailableSlots() = runBlocking {
        val ids = (1..100).toList() + listOf(13, 120, 13, 100, 200)
        val requests = mutableListOf<String>()
        withRepository({ uri ->
            when (uri.path) {
                "/music-api/playlist/detail" -> {
                    assertEquals("88", uri.getQueryParameter("id"))
                    assertEquals("0", uri.getQueryParameter("s"))
                    requests += "manifest"
                    playlistResponse(ids)
                }
                "/music-api/song/detail" -> {
                    val window = requireNotNull(uri.getQueryParameter("ids"))
                    requests += window
                    if (window.startsWith("1,")) {
                        JSONObject("""{"code":200,"songs":[]}""")
                    } else {
                        JSONObject("""{"code":200,"songs":[
                            {"id":100,"name":"已下架"},{"id":120},{"id":13,"name":"副歌"}
                        ],"privileges":[{"id":13,"st":0},{"id":100,"st":-1}]}""")
                    }
                }
                else -> error("Unexpected path: $uri")
            }
        }) { repository ->
            val session = repository.openPlaylist(source.id, "https://music.163.com/#/playlist?id=88")
            assertEquals(ids.map { it.toString() }, session.playlist.trackIds)
            val first = repository.playlistPage(session, 0)
            assertEquals(100, first.nextOffset)
            assertTrue(first.hasMore)
            assertEquals((0..99).toList(), first.entries.map { it.position })
            assertTrue(first.entries.all { !it.canQueue && it.unavailableReason != null })

            val last = repository.playlistPage(session, first.nextOffset)
            assertEquals(105, last.nextOffset)
            assertFalse(last.hasMore)
            assertEquals(listOf(100, 101, 102, 103, 104), last.entries.map { it.position })
            assertEquals(listOf("13", "120", "13", "100", "200"), last.entries.map { it.trackId })
            assertEquals(listOf("副歌", null, "副歌", "已下架", null), last.entries.map { it.track?.title })
            assertEquals(listOf(true, false, true, false, false), last.entries.map { it.canQueue })
            assertEquals(SourcePlaylistPage(emptyList(), 105, false), repository.playlistPage(session, 105))
            assertFailure(SourceErrorKind.CONFIGURATION) { repository.playlistPage(session, 106) }
            assertFailure(SourceErrorKind.CONFIGURATION) { repository.playlistPage(session, 0, limit = 101) }
            assertEquals(listOf("manifest", (1..100).joinToString(","), "13,120,100,200"), requests)
        }
    }

    @Test
    fun rejectedManifestsNeverFetchDetailsAndEmptyPublicPlaylistsNeedNoSongRequest() = runBlocking {
        var response = playlistResponse(emptyList())
        withRepository({ uri ->
            assertEquals("/music-api/playlist/detail", uri.path)
            response
        }) { repository ->
            val empty = repository.openPlaylist(source.id, "88")
            assertEquals(SourcePlaylistPage(emptyList(), 0, false), repository.playlistPage(empty, 0))
            for ((key, value) in listOf(
                "id" to 89, "privacy" to 10, "privacy" to "0", "privacy" to JSONObject.NULL,
                "trackCount" to 1, "trackCount" to 0.0, "trackIds" to JSONObject.NULL,
            )) {
                response = playlistResponse(emptyList())
                response.getJSONObject("playlist").put(key, value)
                assertFailure(SourceErrorKind.PROTOCOL) { repository.openPlaylist(source.id, "88") }
            }
            response = playlistResponse(emptyList())
            response.getJSONObject("playlist").put("trackCount", 10_001)
            assertFailure(SourceErrorKind.RESPONSE_TOO_LARGE) { repository.openPlaylist(source.id, "88") }
        }
    }

    @Test
    fun mismatchedDetailsFailThePageAndRetryUsesTheSameManifestWindow() = runBlocking {
        val details = listOf(
            """{"code":200,"songs":[{"id":4},{"id":4}]}""",
            """{"code":200,"songs":[{"id":6}]}""",
            """{"code":200,"songs":[],"privileges":[{"id":6,"st":-1}]}""",
            """{"code":200,"songs":[null,{"id":5,"name":"Five"}]}""",
        ).iterator()
        withRepository({ uri ->
            if (uri.path == "/music-api/playlist/detail") playlistResponse(listOf(1, 2, 3, 4, 5))
            else {
                assertEquals("4,5", uri.getQueryParameter("ids"))
                JSONObject(details.next())
            }
        }) { repository ->
            val session = repository.openPlaylist(source.id, "88")
            repeat(3) { assertFailure(SourceErrorKind.PROTOCOL) { repository.playlistPage(session, 3) } }
            val retried = repository.playlistPage(session, 3)
            assertEquals(listOf(null, "Five"), retried.entries.map { it.track?.title })
            assertEquals(5, retried.nextOffset)
            assertFalse(retried.hasMore)
        }
    }

    @Test
    fun configurationChangesDuringSearchLyricsOrPageInvalidateThePendingResponse() = runBlocking {
        lateinit var editor: SourceRepository
        var edit = 0
        withRepository({ uri ->
            if (uri.path == "/music-api/playlist/detail") return@withRepository playlistResponse(listOf(1))
            edit++
            editor.save(source.copy(name = "已更名 $edit"))
            when (uri.path) {
                "/music-api/cloudsearch" -> JSONObject("""{"code":200,"result":{"songCount":0}}""")
                "/music-api/lyric" -> JSONObject("""{"code":200,"lrc":{"lyric":"[00:01]旧歌词"}}""")
                "/music-api/song/detail" -> JSONObject("""{"code":200,"songs":[]}""")
                else -> error("Unexpected path: $uri")
            }
        }) { repository ->
            editor = repository
            assertFailure(SourceErrorKind.CONFIGURATION) { repository.search(source.id, "关键词") }
            assertFailure(SourceErrorKind.CONFIGURATION) { repository.lyrics(source.id, "1") }
            val session = repository.openPlaylist(source.id, "88")
            assertFailure(SourceErrorKind.CONFIGURATION) { repository.playlistPage(session, 0) }
            repository.delete(source.id)
            repository.save(source.copy(id = UUID.randomUUID().toString()))
            assertFailure(SourceErrorKind.CONFIGURATION) { repository.playlistSession(session.playlist) }
            assertEquals(3, edit)
        }
    }

    @Test
    fun cancellingTheFirstPageLeavesTheSnapshotAvailableForRetry() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        var published = false
        withRepository({ uri ->
            if (uri.path == "/music-api/playlist/detail") playlistResponse(listOf(10))
            else {
                if (started.complete(Unit)) waiting.await()
                JSONObject("""{"code":200,"songs":[{"id":10,"name":"Retry"}]}""")
            }
        }) { repository ->
            val session = repository.openPlaylist(source.id, "88")
            withTimeout(10_000) {
                val request = launch {
                    repository.playlistPage(session, 0)
                    published = true
                }
                started.await()
                request.cancelAndJoin()
                assertTrue(request.isCancelled)
                assertFalse(published)
                assertEquals("Retry", repository.playlistPage(session, 0).entries.single().track?.title)
            }
        }
    }

    @Test
    fun slowerInitialCatalogCannotOverwriteANewerRefresh() = runBlocking {
        val catalog = MusicSource(name = "目录", type = SourceType.JSON_CATALOG, baseUrl = "https://bridge.invalid/list")
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var requests = 0
        withRepository({ uri ->
            assertEquals("/list", uri.path)
            val version = ++requests
            if (version == 1) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
            JSONObject("""{"schemaVersion":1,"tracks":[
                {"id":"track","title":"version $version","url":"https://audio.invalid/$version"}
            ]}""")
        }) { repository ->
            repository.save(catalog)
            withTimeout(10_000) {
                val slow = async { repository.search(catalog.id, "") }
                firstStarted.await()
                repository.test(catalog.id)
                releaseFirst.complete(Unit)
                slow.await()
                assertEquals("version 2", repository.search(catalog.id, "").tracks.single().title)
                assertEquals("https://audio.invalid/2", repository.resolve(catalog.id, "track").url)
                assertEquals(2, requests)
            }
        }
    }

    @Test
    fun playbackProtocolAndServiceFailuresAreNeverReportedAsSkippableTracks() = runBlocking {
        var response = JSONObject()
        withRepository({ response }) { repository ->
            val valid = JSONObject("""{"id":42,"code":200,"url":"https://audio.invalid/42","freeTrialInfo":"null"}""")
            for (code in listOf<Any>("200", 200.5, 4_294_967_496L)) {
                response = JSONObject().put("code", code).put("data", JSONArray().put(valid))
                assertFailure(SourceErrorKind.PROTOCOL) { repository.resolve(source.id, "42") }
                response = JSONObject().put("code", 200).put("data", JSONArray().put(JSONObject(valid.toString()).put("code", code)))
                assertFailure(SourceErrorKind.PROTOCOL) { repository.resolve(source.id, "42") }
            }
            response = JSONObject().put("code", 200).put("data", JSONArray().put(valid).put(valid))
            assertFailure(SourceErrorKind.PROTOCOL) { repository.resolve(source.id, "42") }
            response = JSONObject().put("code", 200).put("data", JSONArray().put(valid))
            assertFalse(repository.resolve(source.id, "42").isPreview)
            valid.remove("url")
            assertFailure(SourceErrorKind.PROTOCOL) { repository.resolve(source.id, "42") }
            for (code in listOf(429, 503)) {
                valid.put("code", code)
                assertFailure(SourceErrorKind.HTTP) { repository.resolve(source.id, "42") }
            }
        }
    }

    private fun playlistResponse(ids: List<Int>): JSONObject {
        val values = JSONArray()
        for (id in ids) values.put(JSONObject().put("id", id))
        val playlist = JSONObject().put("id", 88).put("name", "公开歌单").put("privacy", 0)
            .put("trackCount", ids.size).put("trackIds", values)
        return JSONObject().put("code", 200).put("playlist", playlist)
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

    private suspend fun withRepository(respond: suspend (Uri) -> JSONObject, block: suspend (SourceRepository) -> Unit) {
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
