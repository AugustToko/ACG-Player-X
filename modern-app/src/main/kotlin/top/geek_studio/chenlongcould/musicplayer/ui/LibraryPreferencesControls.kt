package top.geek_studio.chenlongcould.musicplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.LibrarySortOrder
import top.geek_studio.chenlongcould.musicplayer.data.ListeningFilter

internal val LibrarySortOrder.label: String
    get() = when (this) {
        LibrarySortOrder.DEFAULT -> "分类默认"
        LibrarySortOrder.TITLE -> "歌曲名称"
        LibrarySortOrder.ARTIST -> "艺术家"
        LibrarySortOrder.ALBUM -> "专辑"
        LibrarySortOrder.SHORTEST -> "时长从短到长"
        LibrarySortOrder.LONGEST -> "时长从长到短"
        LibrarySortOrder.NEWEST -> "最近添加"
    }

private val ListeningFilter.label: String
    get() = when (this) {
        ListeningFilter.ALL -> "不限播放状态"
        ListeningFilter.UNPLAYED -> "未播放"
        ListeningFilter.IN_PROGRESS -> "继续听"
        ListeningFilter.COMPLETED -> "已听完"
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryPreferencesControls(
    preferences: LibraryPreferences,
    enabled: Boolean = true,
    onPreferencesChange: (LibraryPreferences) -> Unit,
) {
    var sortingVisible by rememberSaveable { mutableStateOf(false) }
    var rulesVisible by rememberSaveable { mutableStateOf(false) }
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box {
            TextButton(enabled = enabled, onClick = { sortingVisible = true }) {
                Text(if (enabled) "排序：${preferences.sortOrder.label}" else "正在读取筛选设置…")
            }
            DropdownMenu(expanded = sortingVisible && enabled, onDismissRequest = { sortingVisible = false }) {
                LibrarySortOrder.entries.forEach { sort ->
                    DropdownMenuItem(
                        text = { Text(if (sort == preferences.sortOrder) "✓ ${sort.label}" else sort.label) },
                        onClick = {
                            sortingVisible = false
                            onPreferencesChange(preferences.copy(sortOrder = sort))
                        },
                    )
                }
            }
        }
        FilterChip(
            enabled = enabled,
            selected = preferences.hasRules,
            onClick = { rulesVisible = true },
            label = { Text(if (preferences.hasRules) "智能筛选 · 已开启" else "智能筛选") },
        )
        if (preferences.hasRules) {
            TextButton(enabled = enabled, onClick = { onPreferencesChange(preferences.withoutRules()) }) { Text("清除筛选") }
        }
    }
    if (rulesVisible && enabled) {
        LibraryRulesDialog(
            preferences = preferences,
            onApply = { rulesVisible = false; onPreferencesChange(it) },
            onDismiss = { rulesVisible = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryRulesDialog(
    preferences: LibraryPreferences,
    onApply: (LibraryPreferences) -> Unit,
    onDismiss: () -> Unit,
) {
    var favoritesOnly by rememberSaveable { mutableStateOf(preferences.favoritesOnly) }
    var listeningFilter by rememberSaveable { mutableStateOf(preferences.listeningFilter) }
    var minimum by rememberSaveable { mutableStateOf(preferences.minimumDurationMinutes.takeIf { it > 0 }?.toString().orEmpty()) }
    var maximum by rememberSaveable { mutableStateOf(preferences.maximumDurationMinutes.takeIf { it > 0 }?.toString().orEmpty()) }
    var days by rememberSaveable { mutableStateOf(preferences.playedWithinDays.takeIf { it > 0 }?.toString().orEmpty()) }
    var folder by rememberSaveable { mutableStateOf(preferences.folderQuery) }
    val minValue = minimum.toIntOrNull() ?: 0
    val maxValue = maximum.toIntOrNull() ?: 0
    val dayValue = days.toIntOrNull() ?: 0
    val validDuration = minValue <= LibraryPreferences.MAX_DURATION_MINUTES &&
        maxValue <= LibraryPreferences.MAX_DURATION_MINUTES && (maxValue == 0 || maxValue >= minValue)
    val validDays = dayValue <= LibraryPreferences.MAX_WINDOW_DAYS

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("智能筛选") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("在当前分类中同时满足以下条件。设置会自动保存，清除筛选即可恢复。")
                FilterChip(
                    selected = favoritesOnly,
                    onClick = { favoritesOnly = !favoritesOnly },
                    label = { Text("仅收藏歌曲") },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ListeningFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = listeningFilter == filter,
                            onClick = { listeningFilter = filter },
                            label = { Text(filter.label) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuleNumberField(
                        value = minimum, onValueChange = { minimum = it },
                        label = "最短（分钟）", isError = !validDuration, modifier = Modifier.weight(1f),
                    )
                    RuleNumberField(
                        value = maximum, onValueChange = { maximum = it },
                        label = "最长（分钟）", isError = !validDuration, modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    if (validDuration) "留空或 0 表示不限；设置时长条件后不包含未知时长的音频。"
                    else "请输入 0–1440 分钟，最长时长不能小于最短时长。",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (validDuration) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                RuleNumberField(
                    value = days, onValueChange = { days = it },
                    label = "最近多少天内听过", isError = !validDays, modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (validDays) "留空或 0 表示不限；最多 3650 天。" else "天数不能超过 3650。",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (validDays) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it.take(LibraryPreferences.MAX_FOLDER_QUERY_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("文件夹名称或路径包含") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = validDuration && validDays,
                onClick = {
                    onApply(preferences.copy(
                        favoritesOnly = favoritesOnly,
                        listeningFilter = listeningFilter,
                        minimumDurationMinutes = minValue,
                        maximumDurationMinutes = maxValue,
                        playedWithinDays = dayValue,
                        folderQuery = folder,
                    ))
                },
            ) { Text("应用筛选") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun RuleNumberField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { candidate ->
            if (candidate.length <= 4 && candidate.all { it in '0'..'9' }) onValueChange(candidate)
        },
        modifier = modifier,
        label = { Text(label) },
        isError = isError,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
