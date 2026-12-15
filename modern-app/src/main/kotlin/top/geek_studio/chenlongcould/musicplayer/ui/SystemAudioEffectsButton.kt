package top.geek_studio.chenlongcould.musicplayer.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

@Composable
fun SystemAudioEffectsButton(audioSessionId: Int?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    AssistChip(
        modifier = modifier,
        label = { Text("系统音效") },
        onClick = {
            if (audioSessionId == null || audioSessionId <= 0) {
                message = "请先播放歌曲，再打开系统音效。"
            } else {
                val panel = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                    .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
                    .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                    .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                // Launch directly. Package visibility rules can hide a working panel from queries.
                try {
                    context.startActivity(panel)
                } catch (_: ActivityNotFoundException) {
                    message = "这台设备没有可用的系统音效面板。"
                } catch (_: SecurityException) {
                    message = "系统不允许打开音效面板。"
                }
            }
        },
    )
    message?.let { detail ->
        AlertDialog(
            onDismissRequest = { message = null },
            title = { Text("系统音效") },
            text = { Text(detail) },
            confirmButton = {
                TextButton(onClick = { message = null }) { Text("知道了") }
            },
        )
    }
}
