package top.geek_studio.chenlongcould.musicplayer.ui

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.MediaItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.geek_studio.chenlongcould.musicplayer.data.ExternalAudioRequest
import top.geek_studio.chenlongcould.musicplayer.data.ExternalAudioResult
import top.geek_studio.chenlongcould.musicplayer.data.openExternalAudio

internal data class ExternalAudioUiState(
    val loading: Boolean = false,
    val item: MediaItem? = null,
    val error: String? = null,
)

/** Survives rotation, but never saves a temporary URI to a saved-state bundle. */
internal class ExternalAudioViewModel(
    private val load: suspend (ExternalAudioRequest) -> ExternalAudioResult,
) : ViewModel() {
    private val _state = MutableStateFlow(ExternalAudioUiState())
    val state = _state.asStateFlow()
    private var pending: Job? = null

    fun open(request: ExternalAudioRequest?) {
        dismiss()
        if (request == null) return
        _state.value = ExternalAudioUiState(loading = true)
        pending = viewModelScope.launch {
            val result = load(request)
            if (!isActive) return@launch
            _state.value = when (result) {
                is ExternalAudioResult.Ready -> ExternalAudioUiState(item = result.item)
                is ExternalAudioResult.Error -> ExternalAudioUiState(error = result.message)
            }
        }
    }

    fun dismiss() {
        pending?.cancel()
        pending = null
        _state.value = ExternalAudioUiState()
    }

    /** Consume only in the resumed activity. A new intent or cancellation wins over a stale read. */
    fun deliver(play: (MediaItem) -> Boolean) {
        val item = _state.value.item ?: return
        _state.value = if (play(item)) ExternalAudioUiState()
            else ExternalAudioUiState(error = "播放服务暂时无法打开音频，请稍后重试")
    }

    companion object {
        fun factory(context: Context) = viewModelFactory {
            initializer { ExternalAudioViewModel { request -> openExternalAudio(context, request) } }
        }
    }
}

@Composable
internal fun ExternalAudioDialog(state: ExternalAudioUiState, onDismiss: () -> Unit) {
    if (!state.loading && state.error == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (state.loading) "正在打开音频" else "无法打开音频") },
        text = {
            if (state.loading) CircularProgressIndicator()
            else Text(state.error.orEmpty())
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(if (state.loading) "取消" else "知道了") }
        },
    )
}
