package top.geek_studio.chenlongcould.musicplayer.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.geek_studio.chenlongcould.musicplayer.playback.PreparedSourcePlaylistQueue
import top.geek_studio.chenlongcould.musicplayer.sources.MusicSource
import top.geek_studio.chenlongcould.musicplayer.sources.SourceTrack
import top.geek_studio.chenlongcould.musicplayer.sources.SourceType
import top.geek_studio.chenlongcould.musicplayer.ui.components.ArtworkImage
import top.geek_studio.chenlongcould.musicplayer.ui.components.formatDuration

private val SourceType.displayName: String
    get() = when (this) {
        SourceType.NETEASE -> "网易云兼容 API"
        SourceType.JSON_CATALOG -> "JSON 音乐目录"
    }

@Composable
fun SourcesScreen(
    state: SourcesUiState,
    viewModel: SourcesViewModel,
    onPlay: (SourceTrack, List<SourceTrack>) -> Unit,
    onEnqueue: (SourceTrack, Boolean) -> Boolean,
    modifier: Modifier = Modifier,
    onPlayPlaylist: ((PreparedSourcePlaylistQueue) -> Unit)? = null,
    onEnqueuePlaylist: ((PreparedSourcePlaylistQueue) -> Unit)? = null,
) {
    var managing by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<MusicSource?>(null) }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    val showSaved = selectedTab == 1
    val playlistsViewModel: SourcePlaylistsViewModel = composeViewModel()
    val searchListState = rememberLazyListState()
    val savedListState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var enqueueNotice by remember { mutableStateOf<Job?>(null) }
    val readyToPlay = !state.isReadingSources && state.configurationError == null
    val enqueue: (SourceTrack, Boolean) -> Unit = { track, next ->
        enqueueNotice?.cancel()
        snackbar.currentSnackbarData?.dismiss()
        enqueueNotice = if (onEnqueue(track, next)) {
            scope.launch {
                snackbar.showSnackbar(if (next) "已提交下一首播放请求" else "已提交加入队列请求")
            }
        } else null
    }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("音乐源", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            TextButton(onClick = { managing = true }, enabled = state.sources.isNotEmpty()) { Text("管理") }
            TextButton(onClick = { viewModel.openEditor() }, enabled = readyToPlay) { Text("添加") }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(selected = selectedTab == 0, onClick = {
                if (selectedTab == 2) playlistsViewModel.leavePage()
                selectedTab = 0
            }, label = { Text("在线搜索") })
            FilterChip(selected = showSaved, onClick = {
                if (selectedTab == 2) playlistsViewModel.leavePage()
                focus.clearFocus()
                keyboard?.hide()
                selectedTab = 1
            }, label = { Text("在线收藏") })
            FilterChip(selected = selectedTab == 2, onClick = {
                focus.clearFocus()
                keyboard?.hide()
                selectedTab = 2
            }, label = { Text("公开歌单") })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (selectedTab == 2) {
                SourcePlaylistsScreen(
                    viewModel = playlistsViewModel,
                    onPlay = onPlayPlaylist,
                    onAppend = onEnqueuePlaylist,
                )
            } else {
                val sourcesById = remember(state.sources) { state.sources.associateBy(MusicSource::id) }
                val duplicateNames = remember(state.sources) {
                    state.sources.groupingBy(MusicSource::name).eachCount().filterValues { it > 1 }.keys
                }
                val savedQueue = remember(state.savedTracks, sourcesById, readyToPlay) {
                    if (readyToPlay) state.savedTracks.filter { sourcesById[it.sourceId]?.enabled == true } else emptyList()
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = if (showSaved) savedListState else searchListState,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.isReadingSources) item(key = "loading-sources") {
                        CircularProgressIndicator(Modifier.size(24.dp))
                    }
                    state.configurationError?.let { message ->
                        item(key = "configuration-error") {
                            SourceMessage(message, isError = true)
                            TextButton(onClick = viewModel::reloadSources) { Text("重新读取音乐源") }
                        }
                    }
                    state.savedError?.let { message ->
                        item(key = "favorites-error") {
                            SourceMessage(message, isError = true)
                            TextButton(onClick = viewModel::reloadFavorites) { Text("重新读取在线收藏") }
                        }
                    }
                    if (showSaved) {
                        when {
                            state.savedTracks.isNotEmpty() -> {
                                item(key = "favorites-heading") {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("共 ${state.savedTracks.size} 首", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                        TextButton(
                                            enabled = savedQueue.isNotEmpty(),
                                            onClick = { savedQueue.firstOrNull()?.let { onPlay(it, savedQueue) } },
                                        ) { Text("播放可用歌曲 (${savedQueue.size})") }
                                    }
                                }
                                items(state.savedTracks, key = SourceTrack::mediaId, contentType = { "source-track" }) { track ->
                                    val source = sourcesById[track.sourceId]
                                    val name = source?.label(duplicateNames) ?: track.sourceId.take(8)
                                    val sourceLabel = when {
                                        state.isReadingSources -> "$name · 正在读取来源"
                                        state.configurationError != null -> "$name · 来源配置不可用"
                                        source == null -> "$name · 来源已移除"
                                        !source.enabled -> "$name · 来源已停用"
                                        else -> name
                                    }
                                    SourceTrackRow(
                                        track = track,
                                        sourceLabel = sourceLabel,
                                        canPlay = readyToPlay && source?.enabled == true,
                                        isFavorite = true,
                                        favoriteEnabled = state.savedReady && track.mediaId !in state.pendingFavoriteIds,
                                        onSetFavorite = { viewModel.setFavorite(track, it) },
                                        onPlay = { onPlay(track, savedQueue) },
                                        onEnqueue = { enqueue(track, it) },
                                    )
                                }
                            }
                            state.savedReady && state.savedError == null -> item(key = "empty-favorites") {
                                SourceMessage("还没有在线收藏。点搜索结果旁的星标即可收藏歌曲。")
                            }
                            state.savedError == null -> item(key = "loading-favorites") {
                                CircularProgressIndicator(Modifier.size(24.dp))
                            }
                            else -> Unit
                        }
                    } else {
                        sourceSearch(state, viewModel, duplicateNames, onPlay, enqueue) { keyboard?.hide() }
                    }
                }
                SnackbarHost(snackbar, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }

    if (managing) AlertDialog(
        onDismissRequest = { managing = false },
        title = { Text("管理音乐源") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.sources.forEach { source ->
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(source.name, style = MaterialTheme.typography.titleMedium)
                                Text(source.type.displayName, style = MaterialTheme.typography.labelSmall)
                            }
                            Switch(checked = source.enabled, enabled = state.busySourceId == null,
                                modifier = Modifier.semantics { contentDescription = "启用 ${source.name}" },
                                onCheckedChange = { viewModel.setEnabled(source, it) })
                        }
                        Text(source.baseUrl, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row {
                            TextButton(enabled = state.busySourceId == null, onClick = { viewModel.test(source) }) {
                                Text(if (state.busySourceId == source.id) "处理中…" else "测试连接")
                            }
                            TextButton(enabled = state.busySourceId == null, onClick = { managing = false; viewModel.openEditor(source) }) { Text("编辑") }
                            TextButton(enabled = state.busySourceId == null, onClick = { deleting = source }) { Text("删除") }
                        }
                        HorizontalDivider()
                    }
                }
                state.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { managing = false }) { Text("完成") } },
    )

    deleting?.let { source ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("移除 ${source.name}？") },
            text = { Text("队列中的该来源曲目将无法重新解析。重新添加会生成新的音乐源标识。") },
            confirmButton = { TextButton(onClick = { viewModel.delete(source); deleting = null }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
    if (state.isEditorOpen) SourceEditorDialog(state, viewModel::save, viewModel::closeEditor)
}

private fun MusicSource.label(duplicates: Set<String>): String =
    if (name in duplicates) "$name · ${id.take(8)}" else name

private fun LazyListScope.sourceSearch(
    state: SourcesUiState,
    viewModel: SourcesViewModel,
    duplicateNames: Set<String>,
    onPlay: (SourceTrack, List<SourceTrack>) -> Unit,
    onEnqueue: (SourceTrack, Boolean) -> Unit,
    hideKeyboard: () -> Unit,
) {
    val selected = state.selectedSource
    val playable = selected != null && !state.isReadingSources && state.configurationError == null
    if (state.sources.isEmpty() && !state.isReadingSources && state.configurationError == null) {
        item(key = "empty-sources") {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("连接一个音乐源", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("添加自己的网易云兼容 API，或一个包含音频地址的 JSON 音乐目录。搜索、队列和歌词会沿用播放器的操作方式。")
                    Button(onClick = { viewModel.openEditor() }) { Text("添加第一个音乐源") }
                }
            }
        }
    }
    if (state.sources.isNotEmpty()) {
        item(key = "source-selector") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.sources.forEach { source ->
                    FilterChip(
                        selected = source.id == selected?.id,
                        enabled = source.enabled && state.configurationError == null,
                        onClick = { viewModel.selectSource(source.id) },
                        label = { Text(source.label(duplicateNames) + if (source.enabled) "" else " · 已停用") },
                    )
                }
            }
        }
        if (selected == null) item(key = "no-enabled-source") {
            SourceMessage("音乐源均已停用，请在管理中启用一个音乐源。")
        }
    }
    if (selected != null && state.configurationError == null) {
        item(key = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = viewModel::updateQuery,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("搜索 ${selected.name}") },
                    placeholder = { Text("歌曲、歌手或专辑") },
                    trailingIcon = { if (state.query.isNotEmpty()) TextButton(onClick = { viewModel.updateQuery("") }) { Text("清除") } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { hideKeyboard(); viewModel.search() }),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(selected.type.displayName, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { hideKeyboard(); viewModel.search() }, enabled = !state.isSearching) {
                        Text(if (selected.type == SourceType.JSON_CATALOG && state.query.isBlank()) "浏览目录" else "搜索")
                    }
                }
            }
        }
    }
    state.notice?.let { message -> item(key = "notice") { SourceMessage(message) } }
    state.errorMessage?.let { message ->
        item(key = "error") {
            SourceMessage(message, isError = true)
            if (selected != null) TextButton(onClick = { if (state.results.isNotEmpty() && state.hasMore) viewModel.loadMore() else viewModel.search() }) {
                Text("重试")
            }
        }
    }
    if (state.isSearching) item(key = "searching") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text("正在搜索…", style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (state.results.isNotEmpty()) item(key = "result-heading") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("已加载 ${state.results.size} 首", style = MaterialTheme.typography.titleSmall)
            TextButton(enabled = playable, onClick = { onPlay(state.results.first(), state.results) }) { Text("播放已加载") }
        }
    }
    items(state.results, key = SourceTrack::mediaId, contentType = { "source-track" }) { track ->
        SourceTrackRow(
            track = track,
            canPlay = playable && selected?.id == track.sourceId,
            isFavorite = track.mediaId in state.savedIds,
            favoriteEnabled = state.savedReady && track.mediaId !in state.pendingFavoriteIds,
            onSetFavorite = { viewModel.setFavorite(track, it) },
            onPlay = { onPlay(track, state.results) },
            onEnqueue = { onEnqueue(track, it) },
        )
    }
    if (state.hasMore) item(key = "more") {
        TextButton(onClick = viewModel::loadMore, enabled = !state.isLoadingMore, modifier = Modifier.fillMaxWidth()) {
            if (state.isLoadingMore) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text("加载更多")
        }
    }
    if (selected != null && !state.isSearching && state.results.isEmpty() && state.errorMessage == null) {
        item(key = "search-hint") {
            SourceMessage(if (state.hasSearched) "没有找到匹配的曲目，试试其他关键词。" else
                "搜索歌曲、歌手或专辑。")
        }
    }
}

@Composable
private fun SourceTrackRow(
    track: SourceTrack,
    canPlay: Boolean,
    isFavorite: Boolean,
    favoriteEnabled: Boolean,
    onSetFavorite: (Boolean) -> Unit,
    onPlay: () -> Unit,
    onEnqueue: (Boolean) -> Unit,
    sourceLabel: String? = null,
) {
    var menu by remember(track.mediaId, canPlay) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f).clickable(enabled = canPlay, onClickLabel = "播放 ${track.title}", onClick = onPlay)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ArtworkImage(
                artworkUri = track.artworkUrl?.takeIf { canPlay }?.let(Uri::parse),
                fallbackUri = null,
                seed = track.mediaId.hashCode().toLong(),
                modifier = Modifier.size(48.dp),
                cornerRadius = 10.dp,
                requestSize = 96.dp,
            )
            Column(Modifier.weight(1f)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                val artistAndAlbum = listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · ")
                if (artistAndAlbum.isNotEmpty()) Text(
                    artistAndAlbum, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                sourceLabel?.let {
                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (track.durationMs > 0) Text(formatDuration(track.durationMs), style = MaterialTheme.typography.labelSmall)
        }
        SourceFavoriteButton(track.title, isFavorite, favoriteEnabled, onSetFavorite)
        Box {
            TextButton(
                onClick = { menu = true },
                enabled = canPlay,
                modifier = Modifier.size(48.dp).semantics { contentDescription = "${track.title} 的更多操作" },
                contentPadding = PaddingValues(0.dp),
            ) { Text("•••") }
            DropdownMenu(expanded = menu && canPlay, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("下一首播放") }, onClick = { menu = false; onEnqueue(true) })
                DropdownMenuItem(text = { Text("加入队列") }, onClick = { menu = false; onEnqueue(false) })
            }
        }
    }
}

@Composable
internal fun SourceFavoriteButton(
    title: String,
    isFavorite: Boolean,
    favoriteEnabled: Boolean,
    onSetFavorite: (Boolean) -> Unit,
) {
    IconToggleButton(
        checked = isFavorite,
        enabled = favoriteEnabled,
        onCheckedChange = onSetFavorite,
        modifier = Modifier.semantics {
            contentDescription = if (isFavorite) "取消收藏 $title" else "收藏 $title"
        },
    ) { Text(if (isFavorite) "★" else "☆", style = MaterialTheme.typography.titleLarge) }
}

@Composable
private fun SourceMessage(message: String, isError: Boolean = false) {
    Surface(color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Text(message, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SourceEditorDialog(state: SourcesUiState, onSave: (MusicSource) -> Unit, onDismiss: () -> Unit) {
    val existing = state.editingSource
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var url by rememberSaveable(existing?.id) { mutableStateOf(existing?.baseUrl.orEmpty()) }
    var type by rememberSaveable(existing?.id) { mutableStateOf(existing?.type ?: SourceType.NETEASE) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加音乐源" else "编辑音乐源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text("名称") },
                    singleLine = true, enabled = !state.isSaving)
                SourceType.entries.forEach { option ->
                    FilterChip(selected = type == option, onClick = { type = option }, enabled = !state.isSaving && existing == null,
                        label = { Text(option.displayName) })
                }
                if (existing != null) Text("如需更换服务类型，请添加新的音乐源。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = url, onValueChange = { url = it.take(2048) }, label = { Text("HTTPS 地址") },
                    placeholder = { Text(if (type == SourceType.NETEASE) "https://music.example.com/api/" else "https://music.example.com/catalog.json") },
                    singleLine = true, enabled = !state.isSaving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
                Text(if (type == SourceType.NETEASE)
                    "填写自己信任的网易云兼容 API 服务地址。支持匿名搜索、公开歌单、可用音频和歌词；会员曲目可能不可播放或仅能试听。"
                else "填写 schemaVersion=1 的 JSON 目录地址，包含 tracks 数组及每首音频的 HTTPS 地址。支持直接音频文件。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.editorError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && url.isNotBlank() && !state.isSaving, onClick = {
                onSave(MusicSource(id = existing?.id ?: java.util.UUID.randomUUID().toString(), name = name.trim(),
                    type = type, baseUrl = url.trim(), enabled = existing?.enabled ?: true))
            }) { Text(if (state.isSaving) "保存中…" else "保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !state.isSaving) { Text("取消") } },
    )
}
