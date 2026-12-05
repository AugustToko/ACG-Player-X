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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceFavoritesRepositoryTest {
    private val firstTrack = SourceTrack(
        sourceId = UUID.randomUUID().toString(),
        id = "01/青鸟",
        title = "青鸟",
        artist = "测试歌手",
        album = "测试专辑",
        durationMs = 123_000,
        artworkUrl = "https://example.test/signed-path/private-ticket/art?token=private-query#private-fragment",
    )
    private val otherTrack = firstTrack.copy(sourceId = UUID.randomUUID().toString(), title = "另一来源的青鸟")

    @Test
    fun reopenPreservesOrderAndIdentityWithoutPersistingArtworkCredentials() = runBlocking {
        withTempFile { file ->
            withStore(file) { store ->
                val repo = SourceFavoritesRepository(store)
                repo.setFavorite(firstTrack, true)
                repo.setFavorite(otherTrack, true)
                repo.setFavorite(firstTrack, true)
                val raw = store.data.first().asMap().values.single().toString()
                assertFalse(raw.contains("private-ticket"))
                assertFalse(raw.contains("private-query"))
                assertFalse(raw.contains("private-fragment"))
            }
            withStore(file) { reopened ->
                val repo = SourceFavoritesRepository(reopened)
                assertEquals(listOf(otherTrack.copy(artworkUrl = null), firstTrack.copy(artworkUrl = null)), repo.tracks.first())
                // Neither source is configured on this device. Removal only needs the stable pair.
                repo.setFavorite(firstTrack.copy(title = ""), false)
                repo.setFavorite(firstTrack, false)
                assertEquals(listOf(otherTrack.mediaId), repo.tracks.first().map { it.mediaId })
            }
        }
    }

    @Test
    fun simultaneousChangesAreAppliedInsideTheDataStoreTransaction() = runBlocking {
        withTempFile { file ->
            withStore(file) { store ->
                val saved = List(20) { firstTrack.copy(id = "track-$it") }
                coroutineScope {
                    for (track in saved) launch(Dispatchers.IO) {
                        SourceFavoritesRepository(store).setFavorite(track, true)
                    }
                }
                val restored = SourceFavoritesRepository(store).tracks.first()
                assertEquals(saved.size, restored.size)
                assertEquals(saved.map { it.mediaId }.toSet(), restored.map { it.mediaId }.toSet())
            }
        }
    }

    @Test
    fun unknownSchemaIsReportedAndFailedUpdatesPreserveTheOriginalData() = runBlocking {
        withTempFile { file ->
            withStore(file) { store ->
                val repo = SourceFavoritesRepository(store)
                repo.setFavorite(firstTrack, true)
                val key = stringPreferencesKey(store.data.first().asMap().keys.single().name)
                val unknown = """{"version":2,"tracks":[]}"""
                store.edit { it[key] = unknown }
                val readFailure = runCatching { repo.tracks.first() }.exceptionOrNull()
                val writeFailure = runCatching { repo.setFavorite(otherTrack, true) }.exceptionOrNull()
                assertTrue(readFailure is SourceException && readFailure.kind == SourceErrorKind.STORAGE)
                assertTrue(writeFailure is SourceException && writeFailure.kind == SourceErrorKind.STORAGE)
                assertEquals(unknown, store.data.first()[key])
            }
        }
    }

    private suspend fun withTempFile(block: suspend (File) -> Unit) {
        val parent = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File(parent, "favorites-${UUID.randomUUID()}.preferences_pb")
        try {
            block(file)
        } finally {
            file.delete()
        }
    }

    private suspend fun withStore(file: File, block: suspend (DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { file },
        )
        try {
            block(store)
        } finally {
            job.cancelAndJoin()
        }
    }
}
