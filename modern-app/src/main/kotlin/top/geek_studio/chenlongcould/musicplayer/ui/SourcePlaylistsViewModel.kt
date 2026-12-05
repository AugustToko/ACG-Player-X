package top.geek_studio.chenlongcould.musicplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.geek_studio.chenlongcould.musicplayer.playback.PreparedSourcePlaylistQueue
import top.geek_studio.chenlongcould.musicplayer.playback.prepareSourcePlaylistQueue
import top.geek_studio.chenlongcould.musicplayer.sources.MusicSource
import top.geek_studio.chenlongcould.musicplayer.sources.SOURCE_PLAYLIST_PAGE_SIZE
import top.geek_studio.chenlongcould.musicplayer.sources.SavedSourcePlaylist
import top.geek_studio.chenlongcould.musicplayer.sources.SourceErrorKind
import top.geek_studio.chenlongcould.musicplayer.sources.SourceException
import top.geek_studio.chenlongcould.musicplayer.sources.SourcePlaylist
import top.geek_studio.chenlongcould.musicplayer.sources.SourcePlaylistEntry
import top.geek_studio.chenlongcould.musicplayer.sources.SourcePlaylistRepository
import top.geek_studio.chenlongcould.musicplayer.sources.SourcePlaylistSession
import top.geek_studio.chenlongcould.musicplayer.sources.SourceRepository
import top.geek_studio.chenlongcould.musicplayer.sources.SourceType

enum class SourcePlaylistOperation { OPEN, PAGE, SAVE, PLAY, APPEND, DELETE }

data class SourcePlaylistsUiState(
    val sources: List<MusicSource> = emptyList(),
    val sourcesReady: Boolean = false,
    val sourceError: String? = null,
    val selectedSourceId: String? = null,
    val input: String = "",
    val saved: List<SavedSourcePlaylist> = emptyList(),
    val savedReady: Boolean = false,
    val savedError: String? = null,
    val playlist: SourcePlaylist? = null,
    val entries: List<SourcePlaylistEntry> = emptyList(),
    val visibleCount: Int = 0,
    val unavailableCount: Int = 0,
    val openedSaved: Boolean = false,
    val requiresRefresh: Boolean = false,
    val operation: SourcePlaylistOperation? = null,
    val committing: SourcePlaylistOperation? = null,
    val commitError: String? = null,
    val failedOperation: SourcePlaylistOperation? = null,
    val error: String? = null,
    val notice: String? = null,
) {
    val selectedSource: MusicSource?
        get() = sources.firstOrNull { it.id == selectedSourceId && it.type == SourceType.NETEASE && it.enabled }
    val playlistSource: MusicSource?
        get() = sources.firstOrNull { it.id == playlist?.sourceId && it.type == SourceType.NETEASE }
    val sourceAvailable: Boolean
        get() = sourcesReady && sourceError == null && playlistSource?.enabled == true
    val isCommitting: Boolean get() = committing != null
    val busy: Boolean get() = operation != null || isCommitting
    val hasMore: Boolean get() = visibleCount < (playlist?.total ?: 0)
}

/**
 * A browse cursor belongs to one immutable ID manifest and one source configuration. Whole-list
 * actions hydrate every remaining position before publishing a single save or queue operation.
 */
class SourcePlaylistsViewModel(application: Application) : AndroidViewModel(application) {
    private val sources = SourceRepository(application)
    private val saved = SourcePlaylistRepository(application)
    private val _uiState = MutableStateFlow(SourcePlaylistsUiState())
    val uiState = _uiState.asStateFlow()

    private var sourcesJob: Job? = null
    private var savedJob: Job? = null
    private var operationJob: Job? = null
    private var generation = 0L
    private var commitToken: Long? = null
    private var active = false
    private var session: SourcePlaylistSession? = null
    private var operationSource: MusicSource? = null
    private var lastOpen: Pair<String, String>? = null
    private var lastDeleteKey: String? = null

    init {
        reloadSources()
        reloadSaved()
    }

    fun enterPage() { active = true }

    fun leavePage() {
        active = false
        cancelOperation()
    }

    fun reloadSources() {
        sourcesJob?.cancel()
        _uiState.update { it.copy(sourcesReady = false, sourceError = null) }
        sourcesJob = viewModelScope.launch {
            try {
                sources.sources.collect { current ->
                    val requestSource = operationSource
                    val previewSource = session?.source
                    val requestChanged = requestSource != null && current.firstOrNull { it.id == requestSource.id } != requestSource
                    val previewChanged = previewSource != null && current.firstOrNull { it.id == previewSource.id } != previewSource
                    // An import from B can run while an older preview from A remains visible.
                    // Invalidating A must not cancel B, nor may B hide A's obsolete lease.
                    if (previewChanged) session = null
                    if (requestChanged) cancelOperation()
                    _uiState.update { state ->
                        val selection = current.firstOrNull {
                            it.id == state.selectedSourceId && it.type == SourceType.NETEASE && it.enabled
                        } ?: current.firstOrNull { it.type == SourceType.NETEASE && it.enabled }
                        state.copy(
                            sources = current,
                            sourcesReady = true,
                            sourceError = null,
                            selectedSourceId = selection?.id,
                            requiresRefresh = state.requiresRefresh || (previewChanged && !state.openedSaved && state.playlist != null),
                            notice = when {
                                state.isCommitting -> COMMIT_SUBMITTED
                                requestChanged -> "来源配置已更改，已取消当前请求；已读取和保存的条目仍然保留。"
                                previewChanged -> "原预览的来源配置已更改，请刷新该歌单；其他来源的读取不受影响。"
                                else -> state.notice
                            },
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                cancelOperation()
                session = null
                _uiState.update {
                    it.copy(sourcesReady = false, sourceError = safeMessage(failure, "音乐源配置读取失败，请重试"),
                        requiresRefresh = it.playlist != null && !it.openedSaved)
                }
            }
        }
    }

    fun reloadSaved() {
        savedJob?.cancel()
        _uiState.update { it.copy(savedReady = false, savedError = null) }
        savedJob = viewModelScope.launch {
            try {
                saved.playlists.collect { playlists ->
                    _uiState.update { it.copy(saved = playlists, savedReady = true, savedError = null) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update { it.copy(savedReady = false, savedError = safeMessage(failure, "本地歌单读取失败，原数据已保留")) }
            }
        }
    }

    fun selectSource(id: String) {
        if (_uiState.value.sources.none { it.id == id && it.type == SourceType.NETEASE && it.enabled }) return
        if (_uiState.value.selectedSourceId == id) return
        cancelOperation()
        _uiState.update { it.copy(selectedSourceId = id, error = null, notice = if (it.isCommitting) COMMIT_SUBMITTED else null, failedOperation = null) }
    }

    fun updateInput(input: String) {
        if (_uiState.value.input == input) return
        cancelOperation()
        _uiState.update { it.copy(input = input.take(4_096), error = null, notice = if (it.isCommitting) COMMIT_SUBMITTED else null, failedOperation = null) }
    }

    fun importPlaylist() {
        val state = _uiState.value
        val source = state.selectedSource ?: return
        if (!state.sourcesReady || state.sourceError != null || state.input.isBlank()) return
        openRemote(source.id, state.input)
    }

    fun refreshPlaylist() {
        val playlist = _uiState.value.playlist ?: return
        openRemote(playlist.sourceId, playlist.id)
    }

    private fun openRemote(sourceId: String, input: String) {
        // IME actions can still arrive while a request is running. Do not replace the retry
        // target unless this invocation will actually start an operation.
        if (!active || _uiState.value.busy) return
        val source = _uiState.value.sources.firstOrNull {
            it.id == sourceId && it.type == SourceType.NETEASE && it.enabled
        }
        if (source == null) {
            _uiState.update {
                it.copy(error = "原音乐源已停用或移除，请检查来源后重新读取歌单", failedOperation = null)
            }
            return
        }
        lastOpen = sourceId to input
        runOperation(SourcePlaylistOperation.OPEN, source) { token ->
            val opened = sources.openPlaylist(sourceId, input)
            val page = sources.playlistPage(opened, offset = 0)
            checkCurrent(token)
            // Replace the old preview only after both the manifest and its first page succeed.
            session = opened
            _uiState.update {
                it.copy(playlist = opened.playlist, entries = page.entries, visibleCount = page.nextOffset,
                    unavailableCount = page.entries.count { entry -> !entry.canQueue }, openedSaved = false,
                    requiresRefresh = false, notice = if (opened.playlist.total == 0) "这是一张空歌单。" else null)
            }
        }
    }

    fun openSaved(playlist: SavedSourcePlaylist) {
        if (!active) return
        cancelOperation()
        session = null
        _uiState.update {
            it.copy(playlist = playlist.playlist, entries = playlist.entries,
                visibleCount = minOf(SOURCE_PLAYLIST_PAGE_SIZE, playlist.entries.size),
                unavailableCount = playlist.entries.count { entry -> !entry.canQueue },
                openedSaved = true, requiresRefresh = false, error = null,
                notice = if (it.isCommitting) COMMIT_SUBMITTED else null, failedOperation = null)
        }
    }

    fun closePlaylist() {
        cancelOperation()
        session = null
        _uiState.update {
            it.copy(playlist = null, entries = emptyList(), visibleCount = 0, unavailableCount = 0,
                openedSaved = false, requiresRefresh = false, error = null,
                notice = if (it.isCommitting) COMMIT_SUBMITTED else null, failedOperation = null)
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (!active || state.busy || !state.hasMore) return
        // Saved snapshots are already complete; local pagination must work without the source.
        if (state.visibleCount < state.entries.size) {
            _uiState.update { it.copy(visibleCount = minOf(it.visibleCount + SOURCE_PLAYLIST_PAGE_SIZE, it.entries.size)) }
            return
        }
        runOperation(SourcePlaylistOperation.PAGE, state.playlistSource) { token ->
            val current = currentSession()
            loadPage(current, token)
        }
    }

    fun savePlaylist() {
        val state = _uiState.value
        if (!state.savedReady || state.openedSaved) return
        runOperation(SourcePlaylistOperation.SAVE, state.playlistSource) { token ->
            val current = currentSession()
            hydrateAll(current, token)
            sources.ensurePlaylistSource(current)
            checkCurrent(token)
            val entries = _uiState.value.entries
            commitLocal(token, SourcePlaylistOperation.SAVE,
                "已保存完整歌单（${current.playlist.total} 个位置）。只保存歌曲资料，播放仍需联网。") {
                saved.save(current.playlist, entries)
            }
        }
    }

    fun playPlaylist(onPlay: (PreparedSourcePlaylistQueue) -> Unit) = queuePlaylist(SourcePlaylistOperation.PLAY, onPlay)

    fun appendPlaylist(onAppend: (PreparedSourcePlaylistQueue) -> Unit) = queuePlaylist(SourcePlaylistOperation.APPEND, onAppend)

    private fun queuePlaylist(operation: SourcePlaylistOperation, publish: (PreparedSourcePlaylistQueue) -> Unit) {
        runOperation(operation, _uiState.value.playlistSource) { token ->
            val current = currentSession()
            hydrateAll(current, token)
            val entries = _uiState.value.entries
            val tracks = withContext(Dispatchers.Default) {
                buildList {
                    for (entry in entries) {
                        currentCoroutineContext().ensureActive()
                        entry.track?.takeIf { entry.canQueue }?.let(::add)
                    }
                }
            }
            val prepared = prepareSourcePlaylistQueue(tracks)
            sources.ensurePlaylistSource(current)
            checkCurrent(token)
            if (prepared.size == 0) {
                throw SourceException(SourceErrorKind.UNAVAILABLE, "这张歌单没有可加入队列的歌曲；不可用条目仍保留在歌单中。")
            }
            val skipped = entries.size - tracks.size
            // No suspension between the last generation check and the one queue mutation.
            publish(prepared)
            _uiState.update {
                it.copy(notice = "已提交 ${tracks.size} 首歌曲${if (skipped > 0) "，略过 $skipped 个不可用条目" else ""}。播放时仍会检查实际权限。")
            }
        }
    }

    fun deleteSaved(key: String) {
        if (!active || !_uiState.value.savedReady || _uiState.value.busy) return
        lastDeleteKey = key
        runOperation(SourcePlaylistOperation.DELETE) { token ->
            commitLocal(token, SourcePlaylistOperation.DELETE, "已移除本地歌单副本。") { saved.delete(key) }
        }
    }

    fun retry(onPlay: ((PreparedSourcePlaylistQueue) -> Unit)?, onAppend: ((PreparedSourcePlaylistQueue) -> Unit)?) {
        when (_uiState.value.failedOperation) {
            SourcePlaylistOperation.OPEN -> lastOpen?.let { openRemote(it.first, it.second) }
            SourcePlaylistOperation.PAGE -> loadMore()
            SourcePlaylistOperation.SAVE -> savePlaylist()
            SourcePlaylistOperation.PLAY -> onPlay?.let(::playPlaylist)
            SourcePlaylistOperation.APPEND -> onAppend?.let(::appendPlaylist)
            SourcePlaylistOperation.DELETE -> lastDeleteKey?.let(::deleteSaved)
            null -> Unit
        }
    }

    fun cancelOperation() {
        val wasBusy = _uiState.value.busy
        generation++
        operationJob?.cancel()
        operationJob = null
        operationSource = null
        _uiState.update {
            it.copy(operation = null, failedOperation = null,
                notice = when {
                    it.isCommitting -> COMMIT_SUBMITTED
                    wasBusy -> "操作已取消，已读取的歌曲资料仍保留。"
                    else -> it.notice
                })
        }
    }

    fun dismissStatus() {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(notice = null, error = null, commitError = null, failedOperation = null) }
    }

    /**
     * Cancellation is meaningful while fetching/preparing. Once this bounded local transaction is
     * submitted, let its atomic result settle even if the page leaves. No network or queue command
     * is ever non-cancellable. Its global commit indicator is separate from any preview generation.
     */
    private suspend fun commitLocal(
        token: Long,
        operation: SourcePlaylistOperation,
        successMessage: String,
        write: suspend () -> Unit,
    ) {
        checkCurrent(token)
        commitToken = token
        operationSource = null
        _uiState.update { it.copy(committing = operation, commitError = null) }
        withContext(NonCancellable) {
            try {
                write()
                if (active && token == generation) {
                    _uiState.update { it.copy(notice = successMessage) }
                }
            } catch (failure: Exception) {
                // This result concerns the local store, so surface it even if its preview closed.
                // Never overwrite a newer preview's operation/error/retry state.
                if (commitToken == token) {
                    val message = safeMessage(failure, "本地歌单写入失败，原数据已保留")
                    _uiState.update {
                        if (active && token == generation) it.copy(error = message, failedOperation = operation)
                        else it.copy(commitError = message)
                    }
                }
            } finally {
                if (commitToken == token) {
                    commitToken = null
                    _uiState.update { it.copy(committing = null) }
                }
            }
        }
    }

    private suspend fun currentSession(): SourcePlaylistSession {
        val state = _uiState.value
        val playlist = state.playlist ?: throw SourceException(SourceErrorKind.CONFIGURATION, "请先打开一张歌单")
        if (state.requiresRefresh) throw SourceException(SourceErrorKind.CONFIGURATION, "来源配置已更改，请先刷新歌单")
        val current = session?.takeIf { it.playlist.key == playlist.key }
            ?: sources.playlistSession(playlist)
        sources.ensurePlaylistSource(current)
        operationSource = current.source
        return current
    }

    private suspend fun loadPage(current: SourcePlaylistSession, token: Long, reveal: Boolean = true) {
        val previousEntries = _uiState.value.entries
        val offset = previousEntries.size
        val page = sources.playlistPage(current, offset)
        checkCurrent(token)
        val expectedEnd = minOf(offset + SOURCE_PLAYLIST_PAGE_SIZE, current.playlist.total)
        if (page.nextOffset != expectedEnd || page.entries.size != expectedEnd - offset ||
            page.hasMore != (expectedEnd < current.playlist.total)
        ) {
            throw SourceException(SourceErrorKind.PROTOCOL, "歌单分页范围不一致，请刷新歌单后重试")
        }
        // Whole-playlist preparation can build a large immutable prefix. Keep its copying off
        // the UI thread and do not expand the user's visible page just to save or enqueue it.
        val combined = withContext(Dispatchers.Default) { previousEntries + page.entries }
        checkCurrent(token)
        _uiState.update {
            it.copy(entries = combined, visibleCount = if (reveal) page.nextOffset else it.visibleCount,
                unavailableCount = it.unavailableCount + page.entries.count { entry -> !entry.canQueue })
        }
    }

    private suspend fun hydrateAll(current: SourcePlaylistSession, token: Long) {
        while (_uiState.value.entries.size < current.playlist.total) {
            checkCurrent(token)
            loadPage(current, token, reveal = false)
        }
    }

    private fun runOperation(
        operation: SourcePlaylistOperation,
        source: MusicSource? = null,
        block: suspend (Long) -> Unit,
    ) {
        if (!active || _uiState.value.busy) return
        val token = ++generation
        operationSource = source
        _uiState.update { it.copy(operation = operation, failedOperation = null, error = null, notice = null) }
        operationJob = viewModelScope.launch {
            try {
                block(token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (active && token == generation) {
                    _uiState.update {
                        it.copy(error = safeMessage(failure, "歌单操作失败，请重试"), failedOperation = operation)
                    }
                }
            } finally {
                if (token == generation) {
                    operationSource = null
                    _uiState.update { it.copy(operation = null) }
                }
            }
        }
    }

    private suspend fun checkCurrent(token: Long) {
        currentCoroutineContext().ensureActive()
        if (!active || token != generation) throw CancellationException("Playlist request replaced")
    }

    private fun safeMessage(failure: Exception, fallback: String): String =
        (failure as? SourceException)?.message ?: fallback

    private companion object {
        const val COMMIT_SUBMITTED = "本地写入已提交，请在本地歌单列表查看结果。"
    }
}
