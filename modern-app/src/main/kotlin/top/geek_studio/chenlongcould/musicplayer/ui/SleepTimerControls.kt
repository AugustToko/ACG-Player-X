package top.geek_studio.chenlongcould.musicplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.geek_studio.chenlongcould.musicplayer.playback.PlaybackUiState
import top.geek_studio.chenlongcould.musicplayer.playback.SleepTimer
import top.geek_studio.chenlongcould.musicplayer.ui.components.formatDuration

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepTimerControls(
    playback: PlaybackUiState,
    onSetSleepTimer: (Int) -> Unit,
    onStopAfterCurrentTrack: () -> Unit,
    onCancelSleepTimer: () -> Unit,
    onClearSleepTimerError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val active = playback.sleepTimer != SleepTimer.Off
    val canSet = playback.isConnected && playback.mediaId != null && !playback.isEnded
    val status = when (playback.sleepTimer) {
        SleepTimer.Off -> "未开启"
        SleepTimer.EndOfTrack -> "播完本首后暂停"
        is SleepTimer.Countdown -> {
            val remaining = formatDuration(playback.sleepTimerRemainingMs + 999L)
            "剩余 $remaining"
        }
    }

    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = active,
            enabled = canSet || active,
            onClick = { showSettings = true },
            label = { Text(if (active) "睡眠定时 · $status" else "睡眠定时") },
            modifier = Modifier.semantics { if (!active) stateDescription = status },
        )
        if (active) {
            TextButton(onClick = onCancelSleepTimer) { Text("取消定时") }
        }
    }

    if (showSettings) {
        var input by rememberSaveable { mutableStateOf("") }
        val minutes = input.takeIf { value -> value.length in 1..4 && value.all { it in '0'..'9' } }
            ?.toIntOrNull()?.takeIf { it in SleepTimer.allowedMinutes }
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("睡眠定时") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (active) Text(status, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (preset in listOf(15, 30, 60)) {
                            FilledTonalButton(
                                enabled = canSet,
                                onClick = {
                                    showSettings = false
                                    onSetSleepTimer(preset)
                                },
                            ) { Text("$preset 分钟") }
                        }
                        FilledTonalButton(
                            enabled = canSet,
                            onClick = {
                                showSettings = false
                                onStopAfterCurrentTrack()
                            },
                        ) { Text("播完本首后暂停") }
                    }
                    Text(
                        "选择播完本首后暂停时，手动切歌或移除本首会取消定时。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = input,
                        // Retain a fifth character as an invalid value instead of accepting a
                        // truncated four-digit duration when the user pastes a long number.
                        onValueChange = { input = it.take(5) },
                        label = { Text("自定义分钟数") },
                        supportingText = { Text("请输入 1 至 1440 的整数") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        isError = input.isNotEmpty() && minutes == null,
                        enabled = canSet,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (active) {
                        TextButton(onClick = {
                            showSettings = false
                            onCancelSleepTimer()
                        }) { Text("取消定时") }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (minutes != null) {
                            showSettings = false
                            onSetSleepTimer(minutes)
                        }
                    },
                    enabled = canSet && minutes != null,
                ) { Text("设定时长") }
            },
            dismissButton = {
                TextButton(onClick = { showSettings = false }) { Text("关闭") }
            },
        )
    }

    playback.sleepTimerError?.let { message ->
        AlertDialog(
            onDismissRequest = onClearSleepTimerError,
            title = { Text("无法更改睡眠定时") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = onClearSleepTimerError) { Text("知道了") }
            },
        )
    }
}
