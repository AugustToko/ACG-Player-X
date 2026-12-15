package top.geek_studio.chenlongcould.musicplayer.ui

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.LibrarySortOrder

class LibraryPreferencesEditorTest {
    private val original = LibraryPreferences(sortOrder = LibrarySortOrder.ARTIST)
    private val favorites = original.copy(favoritesOnly = true)
    private val recent = original.copy(playedWithinDays = 7)
    private val visible = mutableListOf<LibraryPreferences>()
    private val writes = mutableListOf<LibraryPreferences>()
    private val errors = mutableListOf<String>()
    private var readyCount = 0

    @Test
    fun initialLoadIsSharedAndEditsCannotOverwriteUnreadPreferences() = runBlocking {
        val initial = Pause()
        var reads = 0
        val editor = editor(this, load = {
            reads++
            initial.pause()
            original
        })
        editor.update(favorites)
        editor.load()
        editor.load()
        initial.awaitStart()
        editor.update(recent)
        editor.load()
        yield()
        assertEquals(1, reads)
        assertFalse(editor.isReady)
        assertTrue(visible.isEmpty())
        assertTrue(writes.isEmpty())

        initial.release()
        awaitRequests()
        assertTrue(editor.isReady)
        assertEquals(1, readyCount)
        assertEquals(listOf(original), visible)
        editor.load()
        editor.update(favorites.copy(folderQuery = "  动漫  ", maximumDurationMinutes = -1))
        val expected = favorites.copy(folderQuery = "动漫")
        assertEquals(expected, visible.last())
        awaitRequests()
        assertEquals(listOf(expected), writes)
        assertEquals(1, reads)
    }

    @Test
    fun returningToTheOriginalValueWhileSavingDoesNotReplayTheIntermediateChoice() = runBlocking {
        val first = Pause()
        val editor = editor(this, save = { if (it == favorites) first.pause() })
        editor.load()
        awaitRequests()
        editor.update(favorites)
        first.awaitStart()
        editor.update(original)
        assertEquals(listOf(original, favorites, original), visible)
        yield()
        assertEquals(listOf(favorites), writes)

        first.release()
        awaitRequests()
        assertEquals(listOf(favorites, original), writes)
        assertEquals(listOf(original, favorites, original), visible)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun failingAnOldWriteNeverRollsBackANewerRevisionWithTheSameValue() = runBlocking {
        val first = Pause()
        val editor = editor(this, save = {
            if (writes.size == 1) {
                first.pause()
                throw IOException("old revision")
            }
        })
        editor.load()
        awaitRequests()
        editor.update(favorites)
        first.awaitStart()
        editor.update(recent)
        editor.update(favorites)
        yield()
        assertEquals(listOf(favorites), writes)
        first.release()
        awaitRequests()
        assertEquals(listOf(favorites, favorites), writes)
        assertEquals(listOf(original, favorites, recent, favorites), visible)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun latestWriteFailureRollsBackToTheLastSuccessfulCommitAndAllowsRetry() = runBlocking {
        val first = Pause()
        val editor = editor(this, save = {
            if (it == favorites) first.pause()
            if (writes.size == 2) throw IOException("write failed")
        })
        editor.load()
        awaitRequests()
        editor.update(favorites)
        first.awaitStart()
        editor.update(recent)
        assertEquals(recent, visible.last())
        first.release()
        awaitRequests()
        assertEquals(listOf(favorites, recent), writes)
        assertEquals(listOf(original, favorites, recent, favorites), visible)
        assertEquals(1, errors.size)
        assertTrue(editor.isReady)

        editor.update(recent)
        awaitRequests()
        assertEquals(recent, visible.last())
        assertEquals(listOf(favorites, recent, recent), writes)
        assertEquals(1, errors.size)
    }

    @Test
    fun aFailedReadDoesNotPublishDefaultsAndCanBeRetried() = runBlocking {
        var attempts = 0
        val editor = editor(this, load = {
            if (++attempts == 1) throw IOException("read failed")
            favorites
        })
        editor.load()
        awaitRequests()
        editor.update(original)
        awaitRequests()
        assertFalse(editor.isReady)
        assertEquals(0, readyCount)
        assertEquals(1, errors.size)
        assertTrue(visible.isEmpty())
        assertTrue(writes.isEmpty())

        editor.load()
        awaitRequests()
        assertTrue(editor.isReady)
        assertEquals(1, readyCount)
        assertEquals(2, attempts)
        assertEquals(listOf(favorites), visible)
    }

    @Test
    fun cancelledReadsAndWritesRemainCancelledWithoutShowingStorageErrors() = runBlocking {
        lateinit var readJob: Job
        lateinit var writeJob: Job
        var attempts = 0
        val editor = editor(
            this,
            load = {
                if (++attempts == 1) {
                    readJob = currentCoroutineContext().job
                    throw CancellationException("load cancelled")
                }
                original
            },
            save = {
                writeJob = currentCoroutineContext().job
                throw CancellationException("write cancelled")
            },
        )
        editor.load()
        awaitRequests()
        assertTrue(readJob.isCancelled)
        assertFalse(editor.isReady)
        editor.load()
        awaitRequests()
        editor.update(favorites)
        awaitRequests()
        assertTrue(writeJob.isCancelled)
        assertEquals(listOf(original, favorites), visible)
        assertTrue(errors.isEmpty())
    }

    // The editor launches one child per request on this test scope. A skipped revision may
    // still be queued on the mutex, so drain every pending job before checking final results.
    private suspend fun CoroutineScope.awaitRequests() {
        val pending = coroutineContext.job.children.toList()
        withTimeout(5_000L) { pending.joinAll() }
    }

    private class Pause {
        private val started = CompletableDeferred<Unit>()
        private val resume = CompletableDeferred<Unit>()

        suspend fun pause() {
            started.complete(Unit)
            resume.await()
        }

        suspend fun awaitStart() = withTimeout(5_000L) { started.await() }

        fun release() {
            resume.complete(Unit)
        }
    }

    private fun editor(
        scope: CoroutineScope,
        load: suspend () -> LibraryPreferences = { original },
        save: suspend (LibraryPreferences) -> Unit = {},
    ) = LibraryPreferencesEditor(
        scope = scope,
        load = load,
        save = {
            writes += it
            save(it)
        },
        onChange = { visible += it },
        onReady = { readyCount++ },
        onError = { errors += it },
    )
}
