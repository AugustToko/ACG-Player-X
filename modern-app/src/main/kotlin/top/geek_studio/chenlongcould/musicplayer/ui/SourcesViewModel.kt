package top.geek_studio.chenlongcould.musicplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.geek_studio.chenlongcould.musicplayer.sources.MusicSource
import top.geek_studio.chenlongcould.musicplayer.sources.SourceException
import top.geek_studio.chenlongcould.musicplayer.sources.SourceFavoritesRepository
import top.geek_studio.chenlongcould.musicplayer.sources.SourceRepository
import top.geek_studio.chenlongcould.musicplayer.sources.SourceTrack
import top.geek_studio.chenlongcould.musicplayer.sources.SourceType

data class SourcesUiState(
    val sources: List<MusicSource> = emptyList(),
    val savedTracks: List<SourceTrack> = emptyList(),
    val savedIds: Set<String> = emptySet(),
    val savedReady: Boolean = false,
    val savedError: String? = null,
    val pendingFavoriteIds: Set<String> = emptySet(),
    val isReadingSources: Boolean = true,
    val configurationError: String? = null,
    val selectedSourceId: String? = null,
    val query: String = "",
    val results: List<SourceTrack> = emptyList(),
    val hasSearched: Boolean = false,
    val isSearching: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val errorMessage: String? = null,
    val notice: String? = null,
    val busySourceId: String? = null,
    val isEditorOpen: Boolean = false,
    val editingSource: MusicSource? = null,
    val isSaving: Boolean = false,
    val editorError: String? = null,
) {
    val selectedSource: MusicSource?
        get() = sources.firstOrNull { it.id == selectedSourceId && it.enabled }
}

class SourcesViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = SourceRepository(application)
    private val favorites = SourceFavoritesRepository(application)
    private val _uiState = MutableStateFlow(SourcesUiState())
    val uiState = _uiState.asStateFlow()
    private var sourcesJob: Job? = null
    private var favoritesJob: Job? = null
    private var searchJob: Job? = null
    private var requestGeneration = 0L
    private var nextOffset = 0

    init {
        reloadSources()
        reloadFavorites()
    }

    fun reloadFavorites() {
        favoritesJob?.cancel()
        _uiState.update { it.copy(savedReady = false, savedError = null) }
        favoritesJob = viewModelScope.launch {
            try {
                favorites.tracks.collect { tracks ->
                    val ids = withContext(Dispatchers.Default) {
                        tracks.mapTo(HashSet(tracks.size), SourceTrack::mediaId)
                    }
                    _uiState.update { it.copy(savedTracks = tracks, savedIds = ids, savedReady = true) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update {
                    it.copy(savedReady = false, savedError = safeMessage(failure, "在线收藏读取失败"))
                }
            }
        }
    }

    fun setFavorite(track: SourceTrack, favorite: Boolean) {
        val id = track.mediaId
        val state = _uiState.value
        if (!state.savedReady || id in state.pendingFavoriteIds || (id in state.savedIds) == favorite) return
        _uiState.update { it.copy(pendingFavoriteIds = it.pendingFavoriteIds + id, savedError = null) }
        viewModelScope.launch {
            try {
                favorites.setFavorite(track, favorite)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update { it.copy(savedError = safeMessage(failure, "在线收藏保存失败")) }
            } finally {
                _uiState.update { it.copy(pendingFavoriteIds = it.pendingFavoriteIds - id) }
            }
        }
    }

    fun reloadSources() {
        sourcesJob?.cancel()
        sourcesJob = viewModelScope.launch {
            _uiState.update { it.copy(isReadingSources = true, configurationError = null) }
            try {
                repository.sources.collect { sources ->
                    val previous = _uiState.value.selectedSource
                    val selected = sources.firstOrNull { it.enabled && it.id == previous?.id }
                        ?: sources.firstOrNull { it.enabled }
                    _uiState.update {
                        it.copy(sources = sources, selectedSourceId = selected?.id, isReadingSources = false)
                    }
                    if (previous != selected) invalidateSearch()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                invalidateSearch()
                _uiState.update {
                    it.copy(isReadingSources = false, configurationError = safeMessage(failure, "音乐源配置读取失败，请重试"))
                }
            }
        }
    }

    fun selectSource(id: String) {
        if (_uiState.value.selectedSourceId == id) return
        if (_uiState.value.sources.none { it.id == id && it.enabled }) return
        _uiState.update { it.copy(selectedSourceId = id, notice = null) }
        search()
    }

    fun updateQuery(query: String) {
        _uiState.update { it.copy(query = query.take(200), notice = null) }
        search(debounce = true)
    }

    fun search(debounce: Boolean = false) {
        invalidateSearch()
        val current = _uiState.value
        if (current.configurationError != null) return
        val source = current.selectedSource ?: return
        if (current.query.isBlank() && source.type == SourceType.NETEASE) return
        val generation = requestGeneration
        _uiState.update { it.copy(isSearching = true) }
        searchJob = viewModelScope.launch {
            try {
                if (debounce) delay(350L)
                val page = repository.search(source.id, current.query.trim(), offset = 0, limit = PAGE_SIZE)
                if (generation != requestGeneration) return@launch
                nextOffset = page.tracks.size
                _uiState.update {
                    it.copy(
                        results = page.tracks.distinctBy(SourceTrack::mediaId),
                        isSearching = false,
                        hasSearched = true,
                        hasMore = page.hasMore && page.tracks.isNotEmpty(),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (generation == requestGeneration) _uiState.update {
                    it.copy(isSearching = false, hasSearched = true, errorMessage = safeMessage(failure, "搜索失败，请重试"))
                }
            }
        }
    }

    fun loadMore() {
        val current = _uiState.value
        val source = current.selectedSource ?: return
        if (!current.hasMore || current.isSearching || current.isLoadingMore) return
        val generation = requestGeneration
        _uiState.update { it.copy(isLoadingMore = true, errorMessage = null) }
        searchJob = viewModelScope.launch {
            try {
                val page = repository.search(source.id, current.query.trim(), offset = nextOffset, limit = PAGE_SIZE)
                if (generation != requestGeneration) return@launch
                nextOffset += page.tracks.size
                _uiState.update {
                    val combined = (it.results + page.tracks).distinctBy(SourceTrack::mediaId).take(MAX_RESULTS)
                    it.copy(
                        results = combined,
                        isLoadingMore = false,
                        hasMore = page.hasMore && page.tracks.isNotEmpty() && combined.size < MAX_RESULTS,
                        notice = if (combined.size >= MAX_RESULTS) "已显示前 $MAX_RESULTS 首，请缩小关键词范围" else it.notice,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (generation == requestGeneration) _uiState.update {
                    it.copy(isLoadingMore = false, errorMessage = safeMessage(failure, "后续结果读取失败，请重试"))
                }
            }
        }
    }

    fun openEditor(source: MusicSource? = null) {
        _uiState.update { it.copy(isEditorOpen = true, editingSource = source, editorError = null) }
    }

    fun closeEditor() {
        if (!_uiState.value.isSaving) _uiState.update { it.copy(isEditorOpen = false, editorError = null) }
    }

    fun save(source: MusicSource) {
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(isSaving = true, editorError = null) }
        viewModelScope.launch {
            try {
                repository.save(source)
                _uiState.update { it.copy(isSaving = false, isEditorOpen = false, notice = "音乐源已保存") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update { it.copy(isSaving = false, editorError = safeMessage(failure, "音乐源保存失败")) }
            }
        }
    }

    fun delete(source: MusicSource) = mutate(source.id, "已移除音乐源") { repository.delete(source.id) }

    fun setEnabled(source: MusicSource, enabled: Boolean) =
        mutate(source.id, if (enabled) "音乐源已启用" else "音乐源已停用") { repository.setEnabled(source.id, enabled) }

    fun test(source: MusicSource) =
        mutate(source.id, "${source.name}：接口可用，具体曲目的播放权限以返回结果为准") { repository.test(source.id) }

    private fun mutate(id: String, message: String, operation: suspend () -> Unit) {
        if (_uiState.value.busySourceId != null) return
        _uiState.update { it.copy(busySourceId = id, errorMessage = null, notice = null) }
        viewModelScope.launch {
            try {
                operation()
                _uiState.update { it.copy(busySourceId = null, notice = message) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update { it.copy(busySourceId = null, errorMessage = safeMessage(failure, "音乐源操作失败")) }
            }
        }
    }

    private fun invalidateSearch() {
        requestGeneration++
        searchJob?.cancel()
        nextOffset = 0
        _uiState.update {
            it.copy(results = emptyList(), hasSearched = false, isSearching = false, isLoadingMore = false,
                hasMore = false, errorMessage = null)
        }
    }

    private fun safeMessage(failure: Exception, fallback: String): String =
        (failure as? SourceException)?.message ?: fallback

    private companion object {
        const val PAGE_SIZE = 30
        const val MAX_RESULTS = 500
    }
}
