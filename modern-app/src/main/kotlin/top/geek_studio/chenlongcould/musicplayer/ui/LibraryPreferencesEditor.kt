package top.geek_studio.chenlongcould.musicplayer.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences

/** Read once, then publish user edits immediately while the store commits them in order. */
internal class LibraryPreferencesEditor(
    private val scope: CoroutineScope,
    load: suspend () -> LibraryPreferences,
    private val save: suspend (LibraryPreferences) -> Unit,
    private val onChange: (LibraryPreferences) -> Unit,
    private val onReady: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val readPreferences = load
    private val stateLock = Any()
    private val writes = Mutex()
    private var loading = false
    private var committed: LibraryPreferences? = null
    private var revision = 0L

    val isReady: Boolean get() = synchronized(stateLock) { committed != null }

    fun load() {
        synchronized(stateLock) {
            if (loading || committed != null || !scope.isActive) return
            loading = true
        }
        scope.launch {
            val initial = try {
                readPreferences().normalized()
            } catch (cancelled: CancellationException) {
                synchronized(stateLock) { loading = false }
                throw cancelled
            } catch (_: Exception) {
                synchronized(stateLock) { loading = false }
                ensureActive()
                onError("筛选设置读取失败，请刷新音乐库后重试")
                return@launch
            }
            ensureActive()
            synchronized(stateLock) {
                loading = false
                committed = initial
                onChange(initial)
                onReady()
            }
        }
    }

    fun update(preferences: LibraryPreferences) {
        val next = preferences.normalized()
        val request = synchronized(stateLock) {
            if (committed == null || !scope.isActive) return
            val token = ++revision
            onChange(next)
            token
        }
        scope.launch {
            writes.withLock {
                // Equality cannot identify the latest edit when the user switches A → B → A.
                if (synchronized(stateLock) { request != revision }) return@withLock
                ensureActive()
                try {
                    save(next)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ensureActive()
                    synchronized(stateLock) {
                        if (request == revision) {
                            onChange(checkNotNull(committed))
                            onError("筛选设置保存失败，已恢复上次保存的设置")
                        }
                    }
                    return@withLock
                }
                // A completed write is a valid rollback target even if a newer edit is visible.
                synchronized(stateLock) { committed = next }
            }
        }
    }
}
