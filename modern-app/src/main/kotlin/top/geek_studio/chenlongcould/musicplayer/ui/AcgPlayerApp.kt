package top.geek_studio.chenlongcould.musicplayer.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.geek_studio.chenlongcould.musicplayer.data.UserPlaylist
import top.geek_studio.chenlongcould.musicplayer.data.m3uExportFileName
import top.geek_studio.chenlongcould.musicplayer.ui.components.MiniPlayer

private val AppDestination.label: String
    get() =
        when (this) {
            AppDestination.LIBRARY -> "音乐库"
            AppDestination.SOURCES -> "音乐源"
            AppDestination.NOW_PLAYING -> "播放"
            AppDestination.SETTINGS -> "设置"
        }

private val AppDestination.glyph: String
    get() =
        when (this) {
            AppDestination.LIBRARY -> "♫"
            AppDestination.SOURCES -> "◎"
            AppDestination.NOW_PLAYING -> "▶"
            AppDestination.SETTINGS -> "⚙"
        }

@Composable
fun AcgPlayerApp(
    state: MainUiState,
    viewModel: MainViewModel,
) {
    val context = LocalContext.current
    val playlistViewModel: PlaylistViewModel = viewModel()
    val playlistState by playlistViewModel.uiState.collectAsStateWithLifecycle()
    val latestLibrarySongs by rememberUpdatedState(state.librarySongs)
    val audioPermission =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
        }

    var playlistsVisible by rememberSaveable { mutableStateOf(false) }
    var pendingExportPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var handledExternalAudioLaunch by rememberSaveable { mutableLongStateOf(0L) }
    val actionSnackbar = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(state.externalAudioLaunch) {
        if (state.externalAudioLaunch != handledExternalAudioLaunch) {
            handledExternalAudioLaunch = state.externalAudioLaunch
            playlistsVisible = false
        }
    }
    LaunchedEffect(state.actionError) {
        state.actionError?.let { message ->
            actionSnackbar.showSnackbar(message, actionLabel = "关闭")
            viewModel.clearActionError(message)
        }
    }
    DisposableEffect(lifecycleOwner, audioPermission, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED
                viewModel.onAudioPermissionChanged(granted)
                viewModel.refreshAuthorizedFolderAccess()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    BackHandler(enabled = !playlistsVisible && state.destination != AppDestination.LIBRARY) {
        viewModel.navigateTo(AppDestination.LIBRARY)
    }
    BackHandler(enabled = !playlistsVisible && state.destination == AppDestination.LIBRARY && state.activeFilter != null) {
        viewModel.clearCollectionFilter()
    }

    val audioPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            viewModel.onAudioPermissionChanged(granted)
        }
    var pendingLyricsMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    val lyricsFileLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            val mediaId = pendingLyricsMediaId
            pendingLyricsMediaId = null
            if (uri != null) viewModel.importLyrics(uri, mediaId)
        }
    val musicFolderLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
            uri?.let(viewModel::addAuthorizedFolder)
        }
    val playlistImportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            uri?.let { selected ->
                playlistViewModel.importPlaylist(selected, latestLibrarySongs)
            }
        }
    val playlistExportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/vnd.apple.mpegurl"),
        ) { uri ->
            val playlistId = pendingExportPlaylistId
            pendingExportPlaylistId = null
            if (uri != null && playlistId != null) {
                playlistViewModel.exportPlaylist(
                    playlistId = playlistId,
                    uri = uri,
                    librarySongs = latestLibrarySongs,
                )
            }
        }

    LaunchedEffect(state.section) {
        if (playlistsVisible && state.section != LibrarySection.SONGS) {
            playlistsVisible = false
        }
    }

    BackHandler(
        enabled = playlistsVisible && playlistState.activePlaylist == null,
    ) {
        playlistsVisible = false
    }

    val onImportLyrics: () -> Unit = {
        state.playback.mediaId?.let { mediaId ->
            pendingLyricsMediaId = mediaId
            lyricsFileLauncher.launch(
                arrayOf("text/*", "application/octet-stream", "application/x-lrc"),
            )
        }
    }
    val onAddAuthorizedFolder = {
        musicFolderLauncher.launch(null)
    }
    val onImportPlaylist = {
        playlistImportLauncher.launch(
            arrayOf(
                "application/vnd.apple.mpegurl",
                "audio/x-mpegurl",
                "audio/mpegurl",
                "application/x-mpegurl",
                "text/plain",
                "application/octet-stream",
            ),
        )
    }
    val onExportPlaylist: (UserPlaylist) -> Unit = { playlist ->
        pendingExportPlaylistId = playlist.id
        playlistExportLauncher.launch(m3uExportFileName(playlist.name))
    }
    val onOpenPlaylists = {
        viewModel.showSection(LibrarySection.SONGS)
        viewModel.updateQuery("")
        viewModel.clearCollectionFilter()
        playlistsVisible = true
    }
    val onClosePlaylists = {
        playlistsVisible = false
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 840.dp) {
            ExpandedLayout(
                destination = state.destination,
                playlistsVisible = playlistsVisible,
                onDestinationChange = viewModel::navigateTo,
                onOpenPlaylists = onOpenPlaylists,
                onClosePlaylists = onClosePlaylists,
                state = state,
                viewModel = viewModel,
                playlistState = playlistState,
                playlistViewModel = playlistViewModel,
                onRequestAudioPermission = { audioPermissionLauncher.launch(audioPermission) },
                onImportLyrics = onImportLyrics,
                onAddAuthorizedFolder = onAddAuthorizedFolder,
                onImportPlaylist = onImportPlaylist,
                onExportPlaylist = onExportPlaylist,
            )
        } else {
            CompactLayout(
                destination = state.destination,
                playlistsVisible = playlistsVisible,
                onDestinationChange = viewModel::navigateTo,
                onOpenPlaylists = onOpenPlaylists,
                onClosePlaylists = onClosePlaylists,
                state = state,
                viewModel = viewModel,
                playlistState = playlistState,
                playlistViewModel = playlistViewModel,
                onRequestAudioPermission = { audioPermissionLauncher.launch(audioPermission) },
                onImportLyrics = onImportLyrics,
                onAddAuthorizedFolder = onAddAuthorizedFolder,
                onImportPlaylist = onImportPlaylist,
                onExportPlaylist = onExportPlaylist,
            )
        }
        SnackbarHost(
            hostState = actionSnackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(
                start = 16.dp, end = 16.dp, bottom = if (maxWidth < 840.dp) 100.dp else 16.dp,
            ),
        )
    }
}

@Composable
private fun CompactLayout(
    destination: AppDestination,
    playlistsVisible: Boolean,
    onDestinationChange: (AppDestination) -> Unit,
    onOpenPlaylists: () -> Unit,
    onClosePlaylists: () -> Unit,
    state: MainUiState,
    viewModel: MainViewModel,
    playlistState: PlaylistUiState,
    playlistViewModel: PlaylistViewModel,
    onRequestAudioPermission: () -> Unit,
    onImportLyrics: () -> Unit,
    onAddAuthorizedFolder: () -> Unit,
    onImportPlaylist: () -> Unit,
    onExportPlaylist: (UserPlaylist) -> Unit,
) {
    Scaffold(
        bottomBar = {
            Column {
                if (
                    state.playback.mediaId != null &&
                    (playlistsVisible || destination != AppDestination.NOW_PLAYING)
                ) {
                    MiniPlayer(
                        playback = state.playback,
                        onOpenPlayer = {
                            onClosePlaylists()
                            onDestinationChange(AppDestination.NOW_PLAYING)
                        },
                        onPlayPause = viewModel::togglePlayPause,
                    )
                }

                NavigationBar {
                    NavigationBarItem(
                        selected = playlistsVisible,
                        onClick = onOpenPlaylists,
                        icon = { Text("☷") },
                        label = { Text("歌单") },
                    )
                    AppDestination.entries.forEach { item ->
                        NavigationBarItem(
                            selected = !playlistsVisible && destination == item,
                            onClick = {
                                onClosePlaylists()
                                onDestinationChange(item)
                            },
                            icon = { Text(item.glyph) },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        AppContent(
            playlistsVisible = playlistsVisible,
            destination = destination,
            state = state,
            viewModel = viewModel,
            playlistState = playlistState,
            playlistViewModel = playlistViewModel,
            onRequestAudioPermission = onRequestAudioPermission,
            onImportLyrics = onImportLyrics,
            onAddAuthorizedFolder = onAddAuthorizedFolder,
            onImportPlaylist = onImportPlaylist,
            onExportPlaylist = onExportPlaylist,
            modifier = Modifier.padding(innerPadding),
        )
    }
}

@Composable
private fun ExpandedLayout(
    destination: AppDestination,
    playlistsVisible: Boolean,
    onDestinationChange: (AppDestination) -> Unit,
    onOpenPlaylists: () -> Unit,
    onClosePlaylists: () -> Unit,
    state: MainUiState,
    viewModel: MainViewModel,
    playlistState: PlaylistUiState,
    playlistViewModel: PlaylistViewModel,
    onRequestAudioPermission: () -> Unit,
    onImportLyrics: () -> Unit,
    onAddAuthorizedFolder: () -> Unit,
    onImportPlaylist: () -> Unit,
    onExportPlaylist: (UserPlaylist) -> Unit,
) {
    Row(Modifier.fillMaxSize()) {
        NavigationRail(
            modifier = Modifier.fillMaxHeight(),
        ) {
            NavigationRailItem(
                selected = playlistsVisible,
                onClick = onOpenPlaylists,
                icon = { Text("☷") },
                label = { Text("歌单") },
            )
            AppDestination.entries.forEach { item ->
                NavigationRailItem(
                    selected = !playlistsVisible && destination == item,
                    onClick = {
                        onClosePlaylists()
                        onDestinationChange(item)
                    },
                    icon = { Text(item.glyph) },
                    label = { Text(item.label) },
                )
            }
        }

        Box(
            modifier =
                Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outlineVariant),
        )

        Column(Modifier.weight(1f)) {
            Box(Modifier.weight(1f)) {
                AppContent(
                    playlistsVisible = playlistsVisible,
                    destination = destination,
                    state = state,
                    viewModel = viewModel,
                    playlistState = playlistState,
                    playlistViewModel = playlistViewModel,
                    onRequestAudioPermission = onRequestAudioPermission,
                    onImportLyrics = onImportLyrics,
                    onAddAuthorizedFolder = onAddAuthorizedFolder,
                    onImportPlaylist = onImportPlaylist,
                    onExportPlaylist = onExportPlaylist,
                )
            }

            if (
                state.playback.mediaId != null &&
                (playlistsVisible || destination != AppDestination.NOW_PLAYING)
            ) {
                MiniPlayer(
                    playback = state.playback,
                    onOpenPlayer = {
                        onClosePlaylists()
                        onDestinationChange(AppDestination.NOW_PLAYING)
                    },
                    onPlayPause = viewModel::togglePlayPause,
                )
            }
        }
    }
}

@Composable
private fun AppContent(
    playlistsVisible: Boolean,
    destination: AppDestination,
    state: MainUiState,
    viewModel: MainViewModel,
    playlistState: PlaylistUiState,
    playlistViewModel: PlaylistViewModel,
    onRequestAudioPermission: () -> Unit,
    onImportLyrics: () -> Unit,
    onAddAuthorizedFolder: () -> Unit,
    onImportPlaylist: () -> Unit,
    onExportPlaylist: (UserPlaylist) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sourcePageState = rememberSaveableStateHolder()
    if (playlistsVisible) {
        Column(modifier.fillMaxSize()) {
            PlaylistTransferBar(
                state = playlistState,
                onImport = onImportPlaylist,
                onExport = onExportPlaylist,
                onDismissInfo = playlistViewModel::clearInfoMessage,
            )
            Box(Modifier.weight(1f)) {
                PlaylistsScreen(
                    playlistState = playlistState,
                    librarySongs = state.librarySongs,
                    currentMediaId = state.playback.mediaId,
                    onOpenPlaylist = playlistViewModel::openPlaylist,
                    onClosePlaylist = playlistViewModel::closePlaylist,
                    onCreatePlaylist = playlistViewModel::createPlaylist,
                    onRenamePlaylist = playlistViewModel::renamePlaylist,
                    onDeletePlaylist = playlistViewModel::deletePlaylist,
                    onAddSongs = playlistViewModel::addSongs,
                    onRemoveSong = playlistViewModel::removeSong,
                    onSwapSongs = playlistViewModel::swapSongs,
                    onClearSongs = playlistViewModel::clearSongs,
                    cleanupBlockedReason = state.playlistCleanupBlockedReason(playlistState.activePlaylist),
                    onRemoveUnavailableSongs = { playlistId, missingIds ->
                        // Read the latest scan, even if its Compose update has not run yet.
                        playlistViewModel.removeUnavailableSongs(playlistId, missingIds, viewModel.uiState.value)
                    },
                    onPlaySong = playlistViewModel::playSong,
                    onPlayAll = playlistViewModel::playAll,
                    onClearError = playlistViewModel::clearError,
                    modifier = Modifier.fillMaxSize(),
                )
                PlaylistBatchEditorOverlay(
                    state = playlistState,
                    librarySongs = state.librarySongs,
                    onMoveToStart = playlistViewModel::moveSongsToStart,
                    onMoveToEnd = playlistViewModel::moveSongsToEnd,
                    onRemoveSongs = playlistViewModel::removeSongs,
                    onUndo = playlistViewModel::undoLastPlaylistMutation,
                    onDismissUndo = playlistViewModel::clearUndoMessage,
                    modifier = Modifier.fillMaxSize(),
                )
                PlaylistDragReorderOverlay(
                    state = playlistState,
                    librarySongs = state.librarySongs,
                    onCommitOrder = playlistViewModel::reorderSongs,
                    modifier = Modifier.fillMaxSize(),
                )
                PlaylistImportPreviewDialog(
                    preview = playlistState.importPreview,
                    librarySongs = state.librarySongs,
                    isWorking = playlistState.isWorking,
                    errorMessage = playlistState.errorMessage,
                    onNameChange = playlistViewModel::updateImportPreviewName,
                    onSelectionChange = playlistViewModel::updateImportEntrySelection,
                    onConfirm = playlistViewModel::confirmImportPreview,
                    onDismiss = playlistViewModel::cancelImportPreview,
                    onClearError = playlistViewModel::clearError,
                )
            }
        }
    } else {
        DestinationContent(
            sourcePageState = sourcePageState,
            destination = destination,
            state = state,
            viewModel = viewModel,
            playlistCount = playlistState.playlists.size,
            onRequestAudioPermission = onRequestAudioPermission,
            onImportLyrics = onImportLyrics,
            onAddAuthorizedFolder = onAddAuthorizedFolder,
            modifier = modifier,
        )
    }
}

@Composable
private fun DestinationContent(
    sourcePageState: SaveableStateHolder,
    destination: AppDestination,
    state: MainUiState,
    viewModel: MainViewModel,
    playlistCount: Int,
    onRequestAudioPermission: () -> Unit,
    onImportLyrics: () -> Unit,
    onAddAuthorizedFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (destination) {
        AppDestination.LIBRARY -> {
            LibraryScreen(
                state = state,
                onRequestPermission = onRequestAudioPermission,
                onAddAuthorizedFolder = onAddAuthorizedFolder,
                onRefresh = viewModel::refreshLibrary,
                onQueryChange = viewModel::updateQuery,
                onSectionChange = viewModel::showSection,
                onPreferencesChange = viewModel::setLibraryPreferences,
                onClearCollectionFilter = viewModel::clearCollectionFilter,
                onPlaySong = viewModel::play,
                onToggleFavorite = viewModel::toggleFavorite,
                onClearRecentHistory = viewModel::clearRecentHistory,
                onOpenAlbum = viewModel::openAlbum,
                onOpenArtist = viewModel::openArtist,
                onOpenFolder = viewModel::openFolder,
                modifier = modifier,
            )
        }

        AppDestination.SOURCES -> {
            val sourcesViewModel: SourcesViewModel = viewModel()
            val sourcesState by sourcesViewModel.uiState.collectAsStateWithLifecycle()
            sourcePageState.SaveableStateProvider(AppDestination.SOURCES.name) {
                SourcesScreen(
                    state = sourcesState,
                    viewModel = sourcesViewModel,
                    onPlay = viewModel::playSourceTrack,
                    onEnqueue = viewModel::enqueueSourceTrack,
                    modifier = modifier,
                    onPlayPlaylist = viewModel::playSourcePlaylist,
                    onEnqueuePlaylist = viewModel::enqueueSourcePlaylist,
                )
            }
        }

        AppDestination.NOW_PLAYING -> {
            NowPlayingScreen(
                playback = state.playback,
                lyrics = state.lyrics,
                onSeek = viewModel::seekTo,
                onPrevious = viewModel::skipPrevious,
                onPlayPause = viewModel::togglePlayPause,
                onNext = viewModel::skipNext,
                onShuffle = viewModel::toggleShuffle,
                onRepeat = viewModel::cycleRepeatMode,
                onImportLyrics = onImportLyrics,
                onAdjustLyricsOffset = viewModel::adjustLyricsOffset,
                onResetLyricsOffset = viewModel::resetLyricsOffset,
                onDeleteLyrics = viewModel::deleteLyrics,
                onJumpToQueueItem = viewModel::jumpToQueueItem,
                onMoveQueueItem = viewModel::moveQueueItem,
                onRemoveQueueItem = viewModel::removeQueueItem,
                onClearQueue = viewModel::clearQueue,
                onRetry = viewModel::retryPlayback,
                onPlaybackSpeedChange = viewModel::setPlaybackSpeed,
                onSetSleepTimer = viewModel::setSleepTimer,
                onStopAfterCurrentTrack = viewModel::stopAfterCurrentTrack,
                onCancelSleepTimer = viewModel::cancelSleepTimer,
                onClearSleepTimerError = viewModel::clearSleepTimerError,
                modifier = modifier,
            )
        }

        AppDestination.SETTINGS -> {
            SettingsScreen(
                themeMode = state.themeMode,
                authorizedFolders = state.authorizedFolders,
                libraryWarnings = state.libraryWarnings,
                authorizedFolderError = state.authorizedFolderError,
                isManagingAuthorizedFolders = state.isManagingAuthorizedFolders,
                mediaStoreSongCount = state.mediaStoreSongCount,
                authorizedFolderSongCount = state.authorizedFolderSongCount,
                favoriteSongCount = state.favoriteMediaIds.size,
                recentSongCount = state.recentMediaIds.size,
                playlistCount = playlistCount,
                onThemeModeChange = viewModel::setThemeMode,
                onAddAuthorizedFolder = onAddAuthorizedFolder,
                onRemoveAuthorizedFolder = viewModel::removeAuthorizedFolder,
                onRefreshLibrary = viewModel::refreshLibrary,
                modifier = modifier,
            )
        }
    }
}
