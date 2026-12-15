package top.geek_studio.chenlongcould.musicplayer.sources

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceStorageInstrumentedTest {
    private val source = MusicSource(name = "原来源", type = SourceType.NETEASE, baseUrl = "https://bridge.invalid/")
    private val signed = "https://art.invalid/private-path?ticket=private-query"
    private val playlist = SourcePlaylist(
        sourceId = source.id, id = "9", title = "完整歌单 🎧", creator = "作者", description = "第一行\n第二行",
        trackIds = listOf("15", "16", "15", "17"), artworkUrl = signed, fetchedAtMs = 4_000_000_000L,
    )
    private val track = SourceTrack(source.id, "15", "副歌", "歌手", "专辑", 20_000L, signed)
    private val entries = listOf(
        SourcePlaylistEntry(0, "15", track),
        SourcePlaylistEntry(1, "16", null, "歌曲详情缺失"),
        SourcePlaylistEntry(2, "15", track),
        SourcePlaylistEntry(3, "17", track.copy(id = "17"), "不可用"),
    )

    @Test
    fun damagedSourceDocumentsBlockReadsAndAllEditsWithoutReplacingTheOriginal() = runBlocking {
        withStore { store ->
            val repository = SourceRepository(store) { error("No network expected") }
            repository.save(source)
            val key = stringPreferencesKey(store.data.first().asMap().keys.single().name)
            val original = requireNotNull(store.data.first()[key])
            val cases = listOf(
                original + "{}",
                original.dropLast(1) + ""","sources":[]}""",
                original.dropLast(1) + ""","future":1}""",
                JSONObject(original).put("schemaVersion", 2).toString(),
                JSONObject(original).apply { getJSONArray("sources").getJSONObject(0).put("name", 1) }.toString(),
                JSONObject(original).apply { getJSONArray("sources").getJSONObject(0).put("enabled", "true") }.toString(),
                """{"schemaVersion":1,"sources":""" + "[".repeat(10_000) + "]".repeat(10_000) + "}",
            )
            for (raw in cases) {
                store.edit { it[key] = raw }
                expectFailure(SourceErrorKind.STORAGE) { repository.sources.first() }
                expectFailure(SourceErrorKind.STORAGE) { repository.save(source.copy(name = "替换")) }
                expectFailure(SourceErrorKind.STORAGE) { repository.setEnabled(source.id, false) }
                expectFailure(SourceErrorKind.STORAGE) { repository.delete(source.id) }
                assertEquals(raw, store.data.first()[key])
            }
            store.edit { it[key] = original }
            assertEquals(listOf(source), repository.sources.first())
        }
    }

    @Test
    fun completeSnapshotsRetainDuplicatesAndPlaceholdersWithoutSavingSignedArtwork() = runBlocking {
        withStore { store ->
            val repository = SourcePlaylistRepository(store)
            repository.save(playlist, entries)
            val other = playlist.copy(sourceId = UUID.randomUUID().toString(), trackIds = emptyList())
            repository.save(other, emptyList())
            val raw = store.data.first().asMap().values.single().toString()
            assertFalse(raw.contains("private-path"))
            assertFalse(raw.contains("private-query"))
            val restored = SourcePlaylistRepository(store).playlists.first()
            assertEquals(listOf(other.key, playlist.key), restored.map { it.key })
            assertTrue(restored.first().entries.isEmpty())
            val saved = restored.last()
            assertEquals(playlist.copy(artworkUrl = null), saved.playlist)
            assertEquals(listOf("15", "16", "15", "17"), saved.entries.map { it.trackId })
            assertEquals(listOf(0, 1, 2, 3), saved.entries.map { it.position })
            assertEquals(listOf(true, false, true, false), saved.entries.map { it.canQueue })
            assertEquals(listOf("15", "15"), saved.entries.filter { it.canQueue }.map { it.trackId })
            assertEquals("不可用", saved.entries.last().unavailableReason)
            assertNull(saved.entries[1].track)
            assertTrue(saved.entries.all { it.track?.artworkUrl == null })
            assertEquals(track.mediaId, saved.entries.first().track?.mediaId)
            repository.delete(other.key)
            assertEquals(saved, repository.playlists.first().single())
        }
    }

    @Test
    fun partialCrossSourceAndOutOfOrderUpdatesPreserveTheCompleteSnapshot() = runBlocking {
        withStore { store ->
            val repository = SourcePlaylistRepository(store)
            repository.save(playlist, entries)
            val original = store.data.first()
            val foreign = track.copy(sourceId = UUID.randomUUID().toString())
            for (invalid in listOf(
                entries.dropLast(1), entries.reversed(),
                listOf(entries.first().copy(track = foreign)) + entries.drop(1),
                listOf(entries.first().copy(track = null)) + entries.drop(1),
            )) {
                expectFailure(SourceErrorKind.CONFIGURATION) { repository.save(playlist, invalid) }
                assertEquals(original, store.data.first())
            }
            repository.save(playlist.copy(title = "已更新"), entries)
            assertEquals("已更新", repository.playlists.first().single().playlist.title)
        }
    }

    @Test
    fun invalidStoredPositionsAndUnknownVersionsCannotBeOverwrittenOrDeleted() = runBlocking {
        withStore { store ->
            val repository = SourcePlaylistRepository(store)
            repository.save(playlist, entries)
            val key = stringPreferencesKey(store.data.first().asMap().keys.single().name)
            val original = requireNotNull(store.data.first()[key])
            val shifted = JSONObject(original).apply {
                getJSONArray("playlists").getJSONObject(0).getJSONArray("entries").getJSONObject(2).put("position", 0)
            }
            for (raw in listOf(shifted.toString(), JSONObject(original).put("version", 2).toString())) {
                store.edit { it[key] = raw }
                expectFailure(SourceErrorKind.STORAGE) { repository.playlists.first() }
                expectFailure(SourceErrorKind.STORAGE) { repository.save(playlist, entries) }
                expectFailure(SourceErrorKind.STORAGE) { repository.delete(playlist.key) }
                assertEquals(raw, store.data.first()[key])
            }
        }
    }

    private suspend fun expectFailure(expected: SourceErrorKind, action: suspend () -> Unit) {
        val failure = runCatching { action() }.exceptionOrNull()
        assertTrue("Expected $expected, received $failure", failure is SourceException)
        assertEquals(expected, (failure as SourceException).kind)
    }

    private suspend fun withStore(block: suspend (DataStore<Preferences>) -> Unit) {
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File(directory, "source-data-" + UUID.randomUUID() + ".preferences_pb")
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
        try {
            block(store)
        } finally {
            job.cancelAndJoin()
            file.delete()
        }
    }
}
