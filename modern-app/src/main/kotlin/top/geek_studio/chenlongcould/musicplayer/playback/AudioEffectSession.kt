package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.media3.common.Player

/** Media3 1.11 propagates the active sink ID directly to MediaController. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Player.preparedAudioSessionId(): Int? =
    if (currentMediaItem != null && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)) {
        audioSessionId.takeIf { it > 0 }
    } else null

/**
 * The audio sink can change IDs while the service stays alive. Keep a prepared session open
 * across ordinary pauses. Pair each successful OPEN with a CLOSE on replacement, stop or release.
 */
internal class AudioEffectSession(private val context: Context) {
    private var id: Int? = null
    private var announced = false

    fun update(audioSessionId: Int?) {
        val next = audioSessionId?.takeIf { it > 0 }
        if (next == id) return
        if (announced) id?.let { broadcast(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION, it) }
        id = next
        announced = next != null && broadcast(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION, next)
    }

    private fun broadcast(action: String, sessionId: Int): Boolean =
        try {
            context.sendBroadcast(
                Intent(action)
                    .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                    .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                    .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC),
            )
            true
        } catch (_: SecurityException) {
            // Some devices restrict effects broadcasts. Music playback remains available.
            false
        }
}
