package top.geek_studio.chenlongcould.musicplayer.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.geek_studio.chenlongcould.musicplayer.data.AuthorizedFolder
import top.geek_studio.chenlongcould.musicplayer.data.AuthorizedFolderRepository
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.LibraryStateRepository
import top.geek_studio.chenlongcould.musicplayer.data.MusicRepository
import top.geek_studio.chenlongcould.musicplayer.data.SettingsRepository
import top.geek_studio.chenlongcould.musicplayer.data.ThemeMode
import top.geek_studio.chenlongcould.musicplayer.lyrics.LyricsRepository
import top.geek_studio.chenlongcould.musicplayer.lyrics.LyricsSource
import top.geek_studio.chenlongcould.musicplayer.lyrics.LyricsUiState
import top.geek_studio.chenlongcould.musicplayer.model.Song
import top.geek_studio.chenlongcould.musicplayer.playback.PlayerConnection
import top.geek_studio.chenlongcould.musicplayer.playback.PreparedSourcePlaylistQueue
import top.geek_studio.chenlongcould.musicplayer.playback.toMediaItem
import top.geek_studio.chenlongcould.musicplayer.shortcuts.AppShortcuts
import top.geek_studio.chenlongcould.musicplayer.sources.SourceErrorKind
import top.geek_studio.chenlongcould.musicplayer.sources.SourceException
import top.geek_studio.chenlongcould.musicplayer.sources.SourceTrack

class MainViewModel @JvmOverloads constructor(
    application: Application,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : AndroidViewModel(application) {
    private val musicRepository = MusicRepository(application)
    private val authorizedFolderRepository = AuthorizedFolderRepository(application)
    private val libraryStateRepository = LibraryStateRepository(application)
    private val settingsRepository = SettingsRepository(application)
    private val lyricsRepository = LyricsRepository(application)
    private val playerConnection = PlayerConnection(application, viewModelScope)

    private val _uiState = MutableStateFlow(restoreMainNavigation(savedStateHandle))
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var library: List<Song> = emptyList()
    private var authorizedFolders: List<AuthorizedFolder> = emptyList()
    private var hasLoadedLibrary = false
    private var libraryObserver: AutoCloseable? = null
    private var observerRefreshJob: Job? = null
    private var loadJob: Job? = null
    private var lyricsJob: Job? = null
    private var folderJob: Job? = null
    private var filteringJob: Job? = null
    private val libraryPreferencesEditor = LibraryPreferencesEditor(
        scope = viewModelScope,
        load = { settingsRepository.libraryPreferences.first() },
        save = settingsRepository::setLibraryPreferences,
        onChange = { preferences ->
            _uiState.update { it.copy(libraryPreferences = preferences) }
            publishFilteredLibrary()
        },
        onReady = { _uiState.update { it.copy(libraryPreferencesReady = true) } },
        onError = { message -> _uiState.update { it.copy(actionError = message) } },
    )

    init {
        libraryPreferencesEditor.load()
        viewModelScope.launch {
            settingsRepository.themeMode.collect { mode ->
                _uiState.update { it.copy(themeMode = mode) }
            }
        }

        viewModelScope.launch {
            libraryStateRepository.favoriteMediaIds.collect { mediaIds ->
                _uiState.update { it.copy(favoriteMediaIds = mediaIds) }
                publishFilteredLibrary()
            }
        }

        viewModelScope.launch {
            libraryStateRepository.recentMediaIds.collect { mediaIds ->
                _uiState.update { it.copy(recentMediaIds = mediaIds) }
                publishFilteredLibrary()
            }
        }

        viewModelScope.launch {
            libraryStateRepository.playbackStats.collect { stats ->
                _uiState.update { it.copy(playbackStats = stats) }
                publishFilteredLibrary()
            }
        }

        viewModelScope.launch {
            authorizedFolderRepository.folders.collect { folders ->
                val previousSignature = authorizedFolders.folderSignature()
                authorizedFolders = folders
                _uiState.update {
                    it.copy(
                        authorizedFolders = folders,
                    )
                }

                if (previousSignature != folders.folderSignature()) {
                    loadLibrary(
                        showLoading = !hasLoadedLibrary,
                        refreshAuthorizedFolders = true,
                    )
                }
            }
        }

        viewModelScope.launch {
            playerConnection.state.collect { playback ->
                val previousPlayback = _uiState.value.playback
                _uiState.update { it.copy(playback = playback) }

                if (
                    previousPlayback.mediaId != playback.mediaId ||
                    previousPlayback.mediaUri != playback.mediaUri
                ) {
                    loadLyrics(playback.mediaId, playback.mediaUri)
                }
            }
        }
    }

    fun navigateTo(destination: AppDestination) {
        _uiState.update { it.copy(destination = destination) }
        persistNavigation()
    }

    internal fun playExternalAudio(item: MediaItem): Boolean {
        if (!playerConnection.playMediaItems(listOf(item))) return false
        _uiState.update {
            it.copy(destination = AppDestination.NOW_PLAYING, externalAudioLaunch = it.externalAudioLaunch + 1L)
        }
        persistNavigation()
        return true
    }

    fun handleShortcutAction(action: String?) {
        val targetSection =
            when (action) {
                AppShortcuts.ACTION_OPEN_FAVORITES -> LibrarySection.FAVORITES
                AppShortcuts.ACTION_OPEN_RECENT -> LibrarySection.RECENT
                AppShortcuts.ACTION_OPEN_RECENTLY_ADDED -> LibrarySection.RECENTLY_ADDED
                AppShortcuts.ACTION_OPEN_MOST_PLAYED -> LibrarySection.MOST_PLAYED
                else -> null
            } ?: return

        _uiState.update {
            it.copy(
                destination = AppDestination.LIBRARY,
                section = targetSection,
                query = "",
                activeFilter = null,
            )
        }
        persistNavigation()
        publishFilteredLibrary()
    }

    fun onAudioPermissionChanged(granted: Boolean) {
        val permissionChanged = _uiState.value.hasAudioPermission != granted
        _uiState.update {
            it.copy(
                permissionChecked = true,
                hasAudioPermission = granted,
                errorMessage = if (granted) it.errorMessage else null,
            )
        }

        if (granted) {
            ensureLibraryObserver()
        } else {
            stopLibraryObserver()
        }

        if (_uiState.value.hasLibraryAccess) {
            if (permissionChanged || (!hasLoadedLibrary && loadJob?.isActive != true)) {
                loadLibrary(
                    showLoading = true,
                    refreshAuthorizedFolders = false,
                )
            }
        } else {
            clearLibrary()
        }
    }

    fun refreshLibrary() {
        libraryPreferencesEditor.load()
        authorizedFolderRepository.refreshAvailability()
        loadLibrary(
            showLoading = true,
            refreshAuthorizedFolders = true,
        )
    }

    fun refreshAuthorizedFolderAccess() = authorizedFolderRepository.refreshAvailability()

    fun addAuthorizedFolder(uri: Uri) {
        folderJob?.cancel()
        folderJob =
            viewModelScope.launch {
                _uiState.update {
                    it.copy(
                        isManagingAuthorizedFolders = true,
                        authorizedFolderError = null,
                    )
                }
                try {
                    authorizedFolderRepository.addFolder(uri)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _uiState.update {
                        it.copy(
                            isManagingAuthorizedFolders = false,
                            authorizedFolderError =
                                throwable.localizedMessage ?: "目录授权失败",
                        )
                    }
                } finally {
                    if (isActive) _uiState.update { it.copy(isManagingAuthorizedFolders = false) }
                }
            }
    }

    fun removeAuthorizedFolder(uriString: String) {
        folderJob?.cancel()
        folderJob =
            viewModelScope.launch {
                _uiState.update {
                    it.copy(
                        isManagingAuthorizedFolders = true,
                        authorizedFolderError = null,
                    )
                }
                try {
                    authorizedFolderRepository.removeFolder(uriString)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _uiState.update {
                        it.copy(
                            isManagingAuthorizedFolders = false,
                            authorizedFolderError =
                                throwable.localizedMessage ?: "移除目录失败",
                        )
                    }
                } finally {
                    if (isActive) _uiState.update { it.copy(isManagingAuthorizedFolders = false) }
                }
            }
    }

    fun clearAuthorizedFolderError() {
        _uiState.update { it.copy(authorizedFolderError = null) }
    }

    fun updateQuery(query: String) {
        _uiState.update { it.copy(query = query.take(MAX_SAVED_QUERY_LENGTH)) }
        persistNavigation()
        publishFilteredLibrary(debounce = true)
    }

    fun showSection(section: LibrarySection) {
        _uiState.update {
            it.copy(
                section = section,
                activeFilter = if (section == LibrarySection.SONGS) it.activeFilter else null,
            )
        }
        persistNavigation()
        publishFilteredLibrary()
    }

    fun openAlbum(album: String) {
        openCollection(CollectionType.ALBUM, album, album)
    }

    fun openArtist(artist: String) {
        openCollection(CollectionType.ARTIST, artist, artist)
    }

    fun openFolder(
        folderPath: String,
        folderName: String,
    ) {
        openCollection(CollectionType.FOLDER, folderPath, folderName)
    }

    fun clearCollectionFilter() {
        _uiState.update { it.copy(activeFilter = null) }
        persistNavigation()
        publishFilteredLibrary()
    }

    fun toggleFavorite(song: Song) {
        performLibraryAction("收藏更新失败，请重试") {
            libraryStateRepository.toggleFavorite(song.id.toString())
        }
    }

    fun clearRecentHistory() {
        performLibraryAction("最近播放记录清除失败，请重试") {
            libraryStateRepository.clearRecent()
        }
    }

    fun play(song: Song): Boolean {
        val state = _uiState.value
        val accepted = playerConnection.play(
            song = song,
            queue = state.songs.ifEmpty { library },
            startPositionMs = state.libraryStartPositionMs(song),
        )
        if (!accepted) {
            _uiState.update {
                it.copy(actionError = playerConnection.lastCommandError ?: "播放服务暂时无法接收曲目，请稍后重试")
            }
        }
        return accepted
    }

    fun playSourceTrack(track: SourceTrack, queue: List<SourceTrack>) {
        val index = queue.indexOfFirst { it.sourceId == track.sourceId && it.id == track.id }
        val accepted = if (index >= 0) {
            playerConnection.playMediaItems(queue.map(SourceTrack::toMediaItem), index)
        } else {
            playerConnection.playMediaItems(listOf(track.toMediaItem()))
        }
        if (accepted) {
            navigateTo(AppDestination.NOW_PLAYING)
        } else {
            _uiState.update {
                it.copy(actionError = playerConnection.lastCommandError ?: "播放服务暂时无法接收曲目，请稍后重试")
            }
        }
    }

    fun enqueueSourceTrack(track: SourceTrack, playNext: Boolean): Boolean {
        val accepted = playerConnection.enqueueMediaItems(listOf(track.toMediaItem()), playNext)
        if (!accepted) {
            _uiState.update {
                it.copy(actionError = playerConnection.lastCommandError ?: "曲目加入队列失败，请稍后重试")
            }
        }
        return accepted
    }

    fun playSourcePlaylist(queue: PreparedSourcePlaylistQueue) {
        if (queue.size == 0) return
        if (!playerConnection.playMediaItems(queue.items, ordered = true)) {
            throw SourceException(SourceErrorKind.CONFIGURATION,
                playerConnection.lastCommandError ?: "播放服务暂时无法接收歌单，请稍后重试")
        }
        navigateTo(AppDestination.NOW_PLAYING)
    }

    fun enqueueSourcePlaylist(queue: PreparedSourcePlaylistQueue) {
        if (queue.size == 0) return
        if (!playerConnection.enqueueMediaItems(queue.items)) {
            throw SourceException(SourceErrorKind.CONFIGURATION,
                playerConnection.lastCommandError ?: "播放服务暂时无法接收歌单，请稍后重试")
        }
    }

    fun setPlaybackSpeed(speed: Float) = playerConnection.setPlaybackSpeed(speed)

    fun setSleepTimer(minutes: Int) { playerConnection.setSleepTimer(minutes) }

    fun stopAfterCurrentTrack() { playerConnection.stopAfterCurrentTrack() }

    fun cancelSleepTimer() { playerConnection.cancelSleepTimer() }

    fun clearSleepTimerError() { playerConnection.clearSleepTimerError() }

    fun retryPlayback() = playerConnection.retryPlayback()

    fun togglePlayPause() = playerConnection.togglePlayPause()

    fun skipNext() = playerConnection.skipNext()

    fun skipPrevious() = playerConnection.skipPrevious()

    fun seekTo(positionMs: Long) = playerConnection.seekTo(positionMs)

    fun toggleShuffle() = playerConnection.toggleShuffle()

    fun cycleRepeatMode() = playerConnection.cycleRepeatMode()

    fun jumpToQueueItem(index: Int) = playerConnection.jumpToQueueItem(index)

    fun moveQueueItem(
        fromIndex: Int,
        toIndex: Int,
    ) = playerConnection.moveQueueItem(fromIndex, toIndex)

    fun removeQueueItem(index: Int) = playerConnection.removeQueueItem(index)

    fun clearQueue() = playerConnection.clearQueue()

    fun importLyrics(uri: Uri, mediaId: String?) {
        // Playback can advance while the document picker is on top of the activity.
        if (mediaId.isNullOrBlank() || mediaId != _uiState.value.playback.mediaId) {
            _uiState.update { it.copy(actionError = "当前歌曲已变化，请重新选择歌词文件") }
            return
        }
        lyricsJob?.cancel()
        lyricsJob =
            viewModelScope.launch {
                _uiState.update { state ->
                    if (state.playback.mediaId == mediaId) {
                        state.copy(
                            lyrics = state.lyrics.copy(
                                mediaId = mediaId,
                                isLoading = true,
                                errorMessage = null,
                            ),
                        )
                    } else {
                        state
                    }
                }

                try {
                    val parsed = lyricsRepository.import(mediaId, uri)
                    val userOffsetMs = lyricsRepository.getUserOffsetMs(mediaId)
                    _uiState.update { state ->
                        if (state.playback.mediaId == mediaId) {
                            state.copy(
                                lyrics =
                                    LyricsUiState(
                                        mediaId = mediaId,
                                        lines = parsed.lines,
                                        fileOffsetMs = parsed.fileOffsetMs,
                                        userOffsetMs = userOffsetMs,
                                        source = LyricsSource.IMPORTED,
                                    ),
                            )
                        } else {
                            state
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _uiState.update { state ->
                        if (state.playback.mediaId == mediaId) {
                            state.copy(
                                lyrics =
                                    state.lyrics.copy(
                                        isLoading = false,
                                        errorMessage = throwable.localizedMessage ?: "歌词导入失败",
                                    ),
                            )
                        } else {
                            state
                        }
                    }
                }
            }
    }

    fun adjustLyricsOffset(deltaMs: Long) {
        val current = _uiState.value.lyrics
        val mediaId = current.mediaId ?: return
        val newOffset =
            (current.userOffsetMs + deltaMs)
                .coerceIn(-MAX_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        lyricsRepository.setUserOffsetMs(mediaId, newOffset)
        _uiState.update { state ->
            if (state.lyrics.mediaId == mediaId) {
                state.copy(lyrics = state.lyrics.copy(userOffsetMs = newOffset))
            } else {
                state
            }
        }
    }

    fun resetLyricsOffset() {
        val mediaId = _uiState.value.lyrics.mediaId ?: return
        lyricsRepository.setUserOffsetMs(mediaId, 0L)
        _uiState.update { state ->
            if (state.lyrics.mediaId == mediaId) {
                state.copy(lyrics = state.lyrics.copy(userOffsetMs = 0L))
            } else {
                state
            }
        }
    }

    fun deleteLyrics() {
        val currentState = _uiState.value
        val mediaId = currentState.lyrics.mediaId ?: return
        if (!currentState.lyrics.isImported) return
        val mediaUri = currentState.playback.mediaUri
        lyricsJob?.cancel()
        lyricsJob =
            viewModelScope.launch {
                var deleted = false
                _uiState.update { state ->
                    if (state.playback.mediaId == mediaId) state.copy(
                        lyrics = state.lyrics.copy(isLoading = true, errorMessage = null),
                    ) else state
                }
                try {
                    lyricsRepository.delete(mediaId)
                    deleted = true
                    val resolved = lyricsRepository.resolve(mediaId, mediaUri)
                    val userOffsetMs = lyricsRepository.getUserOffsetMs(mediaId)
                    _uiState.update { state ->
                        if (state.playback.mediaId == mediaId && state.playback.mediaUri == mediaUri) {
                            state.copy(
                                lyrics =
                                    LyricsUiState(
                                        mediaId = mediaId,
                                        lines = resolved?.parsed?.lines.orEmpty(),
                                        fileOffsetMs = resolved?.parsed?.fileOffsetMs ?: 0L,
                                        userOffsetMs = userOffsetMs,
                                        source = resolved?.source,
                                    ),
                            )
                        } else {
                            state
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    _uiState.update { state ->
                        if (state.playback.mediaId == mediaId && state.playback.mediaUri == mediaUri) {
                            if (deleted) {
                                state.copy(lyrics = LyricsUiState(
                                    mediaId = mediaId,
                                    userOffsetMs = lyricsRepository.getUserOffsetMs(mediaId),
                                    errorMessage = "歌词回退失败，请检查音乐源或重新导入 LRC",
                                ))
                            } else {
                                state.copy(lyrics = currentState.lyrics.copy(
                                    isLoading = false,
                                    errorMessage = "歌词删除失败，原有歌词已保留，请重试",
                                ))
                            }
                        } else state
                    }
                }
            }
    }

    fun setThemeMode(mode: ThemeMode) {
        performLibraryAction("外观设置保存失败，请重试") {
            settingsRepository.setThemeMode(mode)
        }
    }

    fun setLibraryPreferences(preferences: LibraryPreferences) {
        libraryPreferencesEditor.update(preferences)
    }

    fun clearActionError(message: String) {
        _uiState.update { if (it.actionError == message) it.copy(actionError = null) else it }
    }

    private fun performLibraryAction(message: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = message) }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onCleared() {
        observerRefreshJob?.cancel()
        loadJob?.cancel()
        lyricsJob?.cancel()
        folderJob?.cancel()
        filteringJob?.cancel()
        stopLibraryObserver()
        playerConnection.close()
        super.onCleared()
    }

    private fun openCollection(
        type: CollectionType,
        value: String,
        label: String,
    ) {
        _uiState.update {
            it.copy(
                query = "",
                section = LibrarySection.SONGS,
                activeFilter = CollectionFilter(type = type, value = value, label = label),
            )
        }
        persistNavigation()
        publishFilteredLibrary()
    }

    private fun loadLibrary(
        showLoading: Boolean,
        refreshAuthorizedFolders: Boolean,
    ) {
        val current = _uiState.value
        if (!current.hasAudioPermission && authorizedFolders.none(AuthorizedFolder::isAvailable)) {
            clearLibrary()
            return
        }

        loadJob?.cancel()
        _uiState.update { it.copy(libraryScanComplete = false) }
        loadJob =
            viewModelScope.launch {
                if (showLoading) {
                    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
                }

                try {
                    val result =
                        musicRepository.loadSongs(
                            includeMediaStore = _uiState.value.hasAudioPermission,
                            authorizedFolders = authorizedFolders,
                            refreshAuthorizedFolders = refreshAuthorizedFolders,
                        )
                    library = result.songs
                    hasLoadedLibrary = true
                    publishFilteredLibrary()
                    _uiState.update {
                        it.copy(
                            librarySongs = result.songs,
                            libraryScanComplete = true,
                            isLoading = false,
                            errorMessage = null,
                            mediaStoreSongCount = result.mediaStoreSongCount,
                            authorizedFolderSongCount = result.authorizedFolderSongCount,
                            libraryWarnings = result.warnings,
                        )
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = throwable.localizedMessage ?: "无法读取本地音乐库",
                        )
                    }
                }
            }
    }

    private fun clearLibrary() {
        loadJob?.cancel()
        filteringJob?.cancel()
        library = emptyList()
        hasLoadedLibrary = false
        _uiState.update {
            it.copy(
                songs = emptyList(),
                librarySongs = emptyList(),
                libraryScanComplete = false,
                totalSongCount = 0,
                mediaStoreSongCount = 0,
                authorizedFolderSongCount = 0,
                playedSongCount = 0,
                unplayedSongCount = 0,
                inProgressSongCount = 0,
                completedSongCount = 0,
                totalPlayCount = 0L,
                totalCompletedCount = 0L,
                totalListenTimeMs = 0L,
                libraryWarnings = emptyList(),
                isLoading = false,
                errorMessage = null,
            )
        }
    }

    private fun loadLyrics(
        mediaId: String?,
        mediaUri: Uri?,
    ) {
        lyricsJob?.cancel()
        if (mediaId == null) {
            _uiState.update { it.copy(lyrics = LyricsUiState()) }
            return
        }

        val userOffsetMs = lyricsRepository.getUserOffsetMs(mediaId)
        _uiState.update {
            it.copy(
                lyrics =
                    LyricsUiState(
                        mediaId = mediaId,
                        userOffsetMs = userOffsetMs,
                        isLoading = true,
                    ),
            )
        }
        lyricsJob =
            viewModelScope.launch {
                try {
                    val resolved = lyricsRepository.resolve(mediaId, mediaUri)
                    _uiState.update { state ->
                        if (state.playback.mediaId == mediaId && state.playback.mediaUri == mediaUri) {
                            state.copy(
                                lyrics =
                                    LyricsUiState(
                                        mediaId = mediaId,
                                        lines = resolved?.parsed?.lines.orEmpty(),
                                        fileOffsetMs = resolved?.parsed?.fileOffsetMs ?: 0L,
                                        userOffsetMs = userOffsetMs,
                                        source = resolved?.source,
                                    ),
                            )
                        } else {
                            state
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _uiState.update { state ->
                        if (state.playback.mediaId == mediaId && state.playback.mediaUri == mediaUri) {
                            state.copy(
                                lyrics =
                                    LyricsUiState(
                                        mediaId = mediaId,
                                        userOffsetMs = userOffsetMs,
                                        errorMessage = throwable.localizedMessage ?: "歌词读取失败",
                                    ),
                            )
                        } else {
                            state
                        }
                    }
                }
            }
    }

    private fun ensureLibraryObserver() {
        if (libraryObserver != null) return
        libraryObserver =
            musicRepository.observeChanges {
                if (!hasLoadedLibrary || !_uiState.value.hasAudioPermission) return@observeChanges
                observerRefreshJob?.cancel()
                observerRefreshJob =
                    viewModelScope.launch {
                        delay(MEDIASTORE_REFRESH_DEBOUNCE_MS)
                        loadLibrary(
                            showLoading = false,
                            refreshAuthorizedFolders = false,
                        )
                    }
            }
    }

    private fun stopLibraryObserver() {
        runCatching { libraryObserver?.close() }
        libraryObserver = null
        observerRefreshJob?.cancel()
        observerRefreshJob = null
    }

    private fun publishFilteredLibrary(debounce: Boolean = false) {
        filteringJob?.cancel()
        val current = _uiState.value
        val library = this.library
        filteringJob = viewModelScope.launch {
            if (debounce) delay(180L)
            val filtered = withContext(Dispatchers.Default) {
                deriveLibraryState(library, current, System.currentTimeMillis())
            }
            // Copy only derived library fields: newer playback/lyrics/UI state must not be replaced.
            _uiState.update {
                it.copy(
                    songs = filtered.songs,
                    librarySongs = filtered.librarySongs,
                    totalSongCount = filtered.totalSongCount,
                    playedSongCount = filtered.playedSongCount,
                    unplayedSongCount = filtered.unplayedSongCount,
                    inProgressSongCount = filtered.inProgressSongCount,
                    completedSongCount = filtered.completedSongCount,
                    totalPlayCount = filtered.totalPlayCount,
                    totalCompletedCount = filtered.totalCompletedCount,
                    totalListenTimeMs = filtered.totalListenTimeMs,
                )
            }
        }
    }

    private fun persistNavigation() = saveMainNavigation(savedStateHandle, _uiState.value)

    private fun List<AuthorizedFolder>.folderSignature(): List<Pair<String, Boolean>> =
        map { it.uriString to it.isAvailable }

    private companion object {
        const val MEDIASTORE_REFRESH_DEBOUNCE_MS = 650L
        const val MAX_LYRICS_OFFSET_MS = 30_000L
    }
}
