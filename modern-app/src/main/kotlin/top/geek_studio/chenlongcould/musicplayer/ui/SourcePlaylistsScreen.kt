package top.geek_studio.chenlongcould.musicplayer.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.geek_studio.chenlongcould.musicplayer.playback.PreparedSourcePlaylistQueue
import top.geek_studio.chenlongcould.musicplayer.sources.MusicSource
import top.geek_studio.chenlongcould.musicplayer.sources.SavedSourcePlaylist
import top.geek_studio.chenlongcould.musicplayer.sources.SourcePlaylistEntry
import top.geek_studio.chenlongcould.musicplayer.sources.SourceType
import top.geek_studio.chenlongcould.musicplayer.ui.components.ArtworkImage
import top.geek_studio.chenlongcould.musicplayer.ui.components.formatDuration

@Composable
fun SourcePlaylistsScreen(
    viewModel: SourcePlaylistsViewModel,
    onPlay: ((PreparedSourcePlaylistQueue) -> Unit)?,
    onAppend: ((PreparedSourcePlaylistQueue) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val libraryListState = rememberLazyListState()
    val detailListState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var deleting by remember { mutableStateOf<SavedSourcePlaylist?>(null) }
    val playlist = state.playlist
    // Keep the immutable list captured by this composition; a large snapshot needs no copied
    // visible prefix each time the preparation progress changes.
    val entries = state.entries
    val visibleCount = minOf(state.visibleCount, entries.size)

    DisposableEffect(viewModel) {
        viewModel.enterPage()
        onDispose { viewModel.leavePage() }
    }
    BackHandler(enabled = (state.busy && !state.isCommitting) || playlist != null) {
        if (state.busy && !state.isCommitting) viewModel.cancelOperation() else viewModel.closePlaylist()
    }
    LaunchedEffect(playlist?.key, playlist?.fetchedAtMs) { detailListState.scrollToItem(0) }
    val readPlaylist: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
        viewModel.importPlaylist()
    }

    Column(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = if (playlist == null) libraryListState else detailListState,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (playlist == null) {
                item(key = "playlist-import") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("导入公开歌单", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("粘贴网易云歌单 ID 或完整分享链接。保存到本机后可以离线查看曲目资料，播放仍需联网。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.sources.filter { it.type == SourceType.NETEASE }.forEach { source ->
                                FilterChip(
                                    selected = source.id == state.selectedSourceId,
                                    enabled = source.enabled && state.sourcesReady && !state.isCommitting,
                                    onClick = { viewModel.selectSource(source.id) },
                                    label = { Text("${source.name} · ${source.id.take(8)}${if (!source.enabled) " · 已停用" else ""}") },
                                )
                            }
                        }
                        if (state.sourcesReady && state.selectedSource == null) {
                            PlaylistMessage("请先添加或启用一个网易云兼容 API 音乐源。已保存的歌单仍可查看。")
                        }
                        OutlinedTextField(
                            value = state.input,
                            onValueChange = viewModel::updateInput,
                            enabled = !state.isCommitting,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("歌单 ID / 分享链接") },
                            placeholder = { Text("https://music.163.com/playlist?id=…") },
                            maxLines = 3,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { readPlaylist() }),
                        )
                        Button(onClick = readPlaylist,
                            enabled = state.sourcesReady && state.selectedSource != null && state.input.isNotBlank() && !state.busy) {
                            Text("读取歌单")
                        }
                    }
                }
            } else {
                item(key = "playlist-header:${playlist.key}") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = viewModel::closePlaylist) { Text("‹ 全部歌单") }
                            Text(if (state.openedSaved) "本地副本" else "在线预览", style = MaterialTheme.typography.labelMedium)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            ArtworkImage(
                                artworkUri = playlist.artworkUrl?.takeIf { state.sourceAvailable }?.let(Uri::parse),
                                fallbackUri = null,
                                seed = playlist.key.hashCode().toLong(),
                                modifier = Modifier.size(72.dp), cornerRadius = 12.dp, requestSize = 144.dp,
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(playlist.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                                if (playlist.creator.isNotBlank()) Text(playlist.creator, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(sourceLabel(state.sources, playlist.sourceId), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (playlist.description.isNotBlank()) Text(playlist.description,
                            style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
                        Text("共 ${playlist.total} 个位置 · 已读取 ${state.entries.size} · 暂不可用 ${state.unavailableCount}",
                            style = MaterialTheme.typography.bodySmall)
                        Text("整单操作会先读取全部曲目资料，再按原顺序提交；不可用条目会跳过。完整播放或试听取决于实际权限。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!state.sourceAvailable && state.sourcesReady) {
                            PlaylistMessage("该歌单的来源已停用或移除，当前可查看本地资料。相同名称的新来源不会替代原来源。")
                        }
                        if (state.requiresRefresh) PlaylistMessage("来源配置已更改，请刷新歌单后再加载、保存或播放。")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onPlay?.let(viewModel::playPlaylist) },
                                enabled = onPlay != null && state.sourceAvailable && !state.requiresRefresh && !state.busy && playlist.total > 0,
                                modifier = Modifier.weight(1f)) { Text("整单播放") }
                            Button(onClick = { onAppend?.let(viewModel::appendPlaylist) },
                                enabled = onAppend != null && state.sourceAvailable && !state.requiresRefresh && !state.busy && playlist.total > 0,
                                modifier = Modifier.weight(1f)) { Text("追加队列") }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (!state.openedSaved) {
                                TextButton(onClick = viewModel::savePlaylist,
                                    enabled = state.savedReady && state.sourceAvailable && !state.requiresRefresh && !state.busy) {
                                    Text(if (state.saved.any { it.key == playlist.key }) "更新本地副本" else "保存到本机")
                                }
                            } else {
                                Text("已保存曲目资料", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(onClick = viewModel::refreshPlaylist, enabled = state.sourceAvailable && !state.busy) {
                                Text("刷新歌单")
                            }
                        }
                    }
                }
            }

            if (!state.sourcesReady && state.sourceError == null) item(key = "playlist-sources-loading") {
                PlaylistProgress("正在读取音乐源…")
            }
            state.sourceError?.let { message -> item(key = "playlist-source-error") {
                PlaylistMessage(message, isError = true)
                TextButton(onClick = viewModel::reloadSources) { Text("重新读取音乐源") }
            } }
            state.savedError?.let { message -> item(key = "playlist-storage-error") {
                PlaylistMessage(message, isError = true)
                TextButton(onClick = viewModel::reloadSaved) { Text("重新读取本地歌单") }
            } }
            if (playlist == null) {
                item(key = "saved-playlist-heading") {
                    HorizontalDivider()
                    Text("本地歌单 (${state.saved.size})", Modifier.padding(top = 16.dp),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                if (!state.savedReady && state.savedError == null) item(key = "saved-playlists-loading") {
                    PlaylistProgress("正在读取本地歌单…")
                }
                if (state.savedReady && state.saved.isEmpty()) item(key = "saved-playlists-empty") {
                    PlaylistMessage("还没有保存的公开歌单。打开歌单后选择「保存到本机」。")
                }
                items(state.saved, key = { "saved:${it.key}" }, contentType = { "saved-playlist" }) { saved ->
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(saved.playlist.title, style = MaterialTheme.typography.titleMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${saved.playlist.total} 个位置 · ${sourceLabel(state.sources, saved.playlist.sourceId)}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { viewModel.openSaved(saved) }) { Text("查看歌单") }
                                TextButton(onClick = { deleting = saved }, enabled = state.savedReady && !state.busy) { Text("删除本地副本") }
                            }
                        }
                    }
                }
            } else {
                items(count = visibleCount, key = { "position:${entries[it].position}" }, contentType = { "playlist-entry" }) { index ->
                    PlaylistEntryRow(entries[index])
                }
                if (state.hasMore) item(key = "playlist-more") {
                    TextButton(onClick = viewModel::loadMore,
                        enabled = !state.busy && (state.visibleCount < state.entries.size || (state.sourceAvailable && !state.requiresRefresh)),
                        modifier = Modifier.fillMaxWidth()) { Text("加载更多 (${state.visibleCount}/${playlist.total})") }
                }
                if (playlist.total == 0) item(key = "playlist-empty") { PlaylistMessage("歌单当前没有歌曲。") }
            }
        }
        PlaylistOperationStatus(
            state = state,
            onCancel = viewModel::cancelOperation,
            onRetry = { viewModel.retry(onPlay, onAppend) },
            onDismiss = viewModel::dismissStatus,
            canRetry = when (state.failedOperation) {
                SourcePlaylistOperation.PLAY -> onPlay != null && state.sourceAvailable && !state.requiresRefresh
                SourcePlaylistOperation.APPEND -> onAppend != null && state.sourceAvailable && !state.requiresRefresh
                SourcePlaylistOperation.SAVE -> state.savedReady && state.sourceAvailable && !state.requiresRefresh
                SourcePlaylistOperation.DELETE -> state.savedReady
                SourcePlaylistOperation.PAGE -> state.sourceAvailable && !state.requiresRefresh
                SourcePlaylistOperation.OPEN -> state.sourcesReady && state.sourceError == null
                null -> false
            },
        )
    }

    deleting?.let { saved -> AlertDialog(
        onDismissRequest = { deleting = null },
        title = { Text("删除本地歌单副本？") },
        text = { Text("将移除本机保存的「${saved.playlist.title}」曲目资料，网易云上的歌单不受影响。") },
        confirmButton = { TextButton(onClick = { viewModel.deleteSaved(saved.key); deleting = null }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
    ) }
}

/** Status and cancellation stay reachable even after the user scrolls to a late playlist page. */
@Composable
private fun PlaylistOperationStatus(
    state: SourcePlaylistsUiState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    canRetry: Boolean,
) {
    val operation = state.committing ?: state.operation
    val failure = state.error ?: state.commitError
    val message = failure ?: state.notice
    if (operation == null && message == null) return
    Surface(modifier = Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (operation != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PlaylistProgress(
                        if (state.isCommitting) {
                            if (operation == SourcePlaylistOperation.SAVE) "正在保存完整歌单…" else "正在删除本地副本…"
                        } else operationLabel(operation, state.entries.size, state.playlist?.total),
                        Modifier.weight(1f),
                    )
                    if (!state.isCommitting) TextButton(onClick = onCancel) { Text("取消") }
                }
                if (state.isCommitting) Text("本地操作已提交，可以返回歌单列表。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (message != null) {
                Text(message, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failure != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (failure != null && canRetry) TextButton(onClick = onRetry) { Text("重试当前操作") }
                    TextButton(onClick = onDismiss) { Text("关闭提示") }
                }
            }
        }
    }
}

@Composable
private fun PlaylistEntryRow(entry: SourcePlaylistEntry) {
    val track = entry.track
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text((entry.position + 1).toString(), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(track?.title ?: "未返回详情的歌曲 · ${entry.trackId}", style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (track != null) Text(listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!entry.canQueue) Text(entry.unavailableReason ?: "暂不可用，整单播放时将跳过", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
        if (track != null && track.durationMs > 0) Text(formatDuration(track.durationMs), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun PlaylistProgress(message: String, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(message, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PlaylistMessage(message: String, isError: Boolean = false) {
    Text(message, style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun sourceLabel(sources: List<MusicSource>, id: String): String {
    val source = sources.firstOrNull { it.id == id }
    return when {
        source == null -> "来源 ${id.take(8)} · 已移除"
        !source.enabled -> "${source.name} · ${id.take(8)} · 已停用"
        else -> "${source.name} · ${id.take(8)}"
    }
}

private fun operationLabel(operation: SourcePlaylistOperation, loaded: Int, total: Int?): String = when (operation) {
    SourcePlaylistOperation.OPEN -> "正在读取歌单…"
    SourcePlaylistOperation.PAGE -> "正在读取下一页…"
    SourcePlaylistOperation.SAVE -> "正在准备本地副本 ($loaded/${total ?: 0})…"
    SourcePlaylistOperation.PLAY -> "正在准备整单播放 ($loaded/${total ?: 0})…"
    SourcePlaylistOperation.APPEND -> "正在准备追加队列 ($loaded/${total ?: 0})…"
    SourcePlaylistOperation.DELETE -> "正在移除本地副本…"
}
