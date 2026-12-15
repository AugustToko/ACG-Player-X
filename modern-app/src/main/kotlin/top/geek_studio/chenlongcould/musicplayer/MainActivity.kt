package top.geek_studio.chenlongcould.musicplayer

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import top.geek_studio.chenlongcould.musicplayer.data.ExternalAudioRequest
import top.geek_studio.chenlongcould.musicplayer.shortcuts.AppShortcuts
import top.geek_studio.chenlongcould.musicplayer.ui.AcgPlayerApp
import top.geek_studio.chenlongcould.musicplayer.ui.ExternalAudioDialog
import top.geek_studio.chenlongcould.musicplayer.ui.ExternalAudioViewModel
import top.geek_studio.chenlongcould.musicplayer.ui.MainViewModel
import top.geek_studio.chenlongcould.musicplayer.ui.theme.AcgPlayerTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val externalAudio by viewModels<ExternalAudioViewModel> {
        ExternalAudioViewModel.factory(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Activity 1.13 seeds SavedStateHandle from intent extras. Only the filter fields and
        // grant flags are part of this exported entry point, never caller-supplied view state.
        intent?.let { setIntent(it.launchFieldsOnly()) }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppShortcuts.publish(this)
        if (savedInstanceState == null) dispatchLaunchIntent(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                externalAudio.state.collect { state ->
                    if (state.item != null) externalAudio.deliver(viewModel::playExternalAudio)
                }
            }
        }

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val openState by externalAudio.state.collectAsStateWithLifecycle()

            AcgPlayerTheme(themeMode = state.themeMode) {
                AcgPlayerApp(
                    state = state,
                    viewModel = viewModel,
                )
                ExternalAudioDialog(openState, onDismiss = externalAudio::dismiss)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        val launch = intent.launchFieldsOnly()
        super.onNewIntent(launch)
        setIntent(launch)
        dispatchLaunchIntent(launch)
    }

    private fun dispatchLaunchIntent(intent: Intent?) {
        externalAudio.open(ExternalAudioRequest.from(intent))
        dispatchShortcutAction(intent?.action)
    }

    internal fun dispatchShortcutAction(action: String?) {
        viewModel.handleShortcutAction(action)
    }
}

internal fun Intent.launchFieldsOnly(): Intent = cloneFilter().setFlags(flags)
