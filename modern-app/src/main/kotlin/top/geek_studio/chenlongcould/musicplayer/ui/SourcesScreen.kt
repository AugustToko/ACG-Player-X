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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    onEnqueue: (SourceTrack, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var managing by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<MusicSource?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val selected = state.selectedSource

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("音乐源", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("让你的音乐库延伸到云端", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { managing = true }, enabled = state.sources.isNotEmpty()) { Text("管理") }
                TextButton(onClick = { viewModel.openEditor() }, enabled = state.configurationError == null) { Text("添加") }
            }
        }
        if (state.isReadingSources) item(key = "loading-sources") { CircularProgressIndicator(Modifier.size(24.dp)) }
        state.configurationError?.let { message ->
            item(key = "configuration-error") {
                SourceMessage(message, isError = true)
                TextButton(onClick = viewModel::reloadSources) { Text("重新读取音乐源") }
            }
        }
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
                            label = { Text(source.name + if (source.enabled) "" else " · 已停用") },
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
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); viewModel.search() }),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(selected.type.displayName, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { keyboard?.hide(); viewModel.search() }, enabled = !state.isSearching) {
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
                TextButton(onClick = { onPlay(state.results.first(), state.results) }) { Text("播放已加载") }
            }
        }
        items(state.results, key = SourceTrack::mediaId, contentType = { "source-track" }) { track ->
            SourceTrackRow(track, onPlay = { onPlay(track, state.results) }, onEnqueue = { next ->
                onEnqueue(track, next)
                viewModel.showNotice(if (next) "已设为下一首播放" else "已加入播放队列")
            })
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
                    "搜索后点选歌曲即可播放，也可以将歌曲加入现有队列。")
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

@Composable
private fun SourceTrackRow(track: SourceTrack, onPlay: () -> Unit, onEnqueue: (Boolean) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ArtworkImage(artworkUri = track.artworkUrl?.let(Uri::parse), fallbackUri = null,
            seed = track.mediaId.hashCode().toLong(), modifier = Modifier.size(52.dp), cornerRadius = 10.dp,
            requestSize = 96.dp)
        Column(Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (track.durationMs > 0) Text(formatDuration(track.durationMs), style = MaterialTheme.typography.labelSmall)
        Box {
            TextButton(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = "${track.title} 的更多操作" },
                contentPadding = PaddingValues(4.dp)) { Text("•••") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("下一首播放") }, onClick = { menu = false; onEnqueue(true) })
                DropdownMenuItem(text = { Text("加入队列") }, onClick = { menu = false; onEnqueue(false) })
            }
        }
    }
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
                    "填写自己信任的网易云兼容 API 服务地址。当前支持匿名搜索、可用音频和歌词；会员曲目可能不可播放或仅能试听。"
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
