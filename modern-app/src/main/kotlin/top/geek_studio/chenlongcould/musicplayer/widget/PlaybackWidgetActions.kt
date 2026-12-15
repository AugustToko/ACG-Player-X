package top.geek_studio.chenlongcould.musicplayer.widget

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.geek_studio.chenlongcould.musicplayer.playback.PlaybackService
import top.geek_studio.chenlongcould.musicplayer.playback.SESSION_QUEUE_READY
import top.geek_studio.chenlongcould.musicplayer.playback.SESSION_QUEUE_RESTORE_ERROR
import top.geek_studio.chenlongcould.musicplayer.playback.skipBackward
import top.geek_studio.chenlongcould.musicplayer.playback.skipForward
import top.geek_studio.chenlongcould.musicplayer.playback.togglePlayback

class TogglePlaybackWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        controlPlayback(context, glanceId, Player::togglePlayback)
}

class PreviousPlaybackWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        controlPlayback(context, glanceId, Player::skipBackward)
}

class NextPlaybackWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        controlPlayback(context, glanceId, Player::skipForward)
}

private val widgetCommands = Mutex()
private const val CONTROLLER_TIMEOUT_MS = 7_000L

private suspend fun controlPlayback(
    context: Context,
    glanceId: GlanceId,
    command: (Player) -> Unit,
) {
    val app = context.applicationContext
    val delivered = try {
        // Keep rapid taps ordered and leave time for Glance to update within its broadcast budget.
        withTimeoutOrNull(CONTROLLER_TIMEOUT_MS) {
            widgetCommands.withLock {
                val snapshot = runWidgetCommand(app, command) ?: return@withLock false
                withContext(Dispatchers.IO) { PlaybackWidgetStateStore(app).write(snapshot) }
                true
            }
        } == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
    if (delivered) {
        PlaybackWidget().update(app, glanceId)
    } else {
        withContext(Dispatchers.Main.immediate) {
            Toast.makeText(app, "播放服务暂时不可用，请打开播放器重试", Toast.LENGTH_SHORT).show()
        }
    }
}

internal suspend fun runWidgetCommand(
    context: Context,
    command: (Player) -> Unit,
): PlaybackWidgetState? = withContext(Dispatchers.Main.immediate) {
    val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
    val connected = CompletableDeferred<MediaController?>()
    val queue = WidgetQueueGate()
    val listener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            queue.update(
                ready = extras.getBoolean(SESSION_QUEUE_READY),
                failed = !controller.isConnected || extras.getString(SESSION_QUEUE_RESTORE_ERROR) != null,
            )
        }

        override fun onDisconnected(controller: MediaController) {
            connected.complete(null)
            queue.update(ready = false, failed = true)
        }
    }
    val future = MediaController.Builder(context, token)
        .setApplicationLooper(Looper.getMainLooper())
        .setListener(listener)
        .buildAsync()
    try {
        future.addListener(
            { connected.complete(runCatching { future.get() }.getOrNull()) },
            ContextCompat.getMainExecutor(context),
        )
        val player = connected.await() ?: return@withContext null
        // The service may have finished restoring before this controller subscribed.
        listener.onExtrasChanged(player, player.sessionExtras)
        if (!queue.awaitReady() || !player.isConnected ||
            !player.sessionExtras.getBoolean(SESSION_QUEUE_READY) ||
            player.sessionExtras.getString(SESSION_QUEUE_RESTORE_ERROR) != null
        ) return@withContext null
        if (player.mediaItemCount > 0) command(player)
        player.toPlaybackWidgetState()
    } finally {
        // Covers cancellation before connection as well as a controller already delivering commands.
        MediaController.releaseFuture(future)
    }
}
