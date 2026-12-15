package top.geek_studio.chenlongcould.musicplayer.playback

import androidx.media3.common.Player

/** Shared by the app and its widget. A pending play during buffering must be pausable too. */
internal fun Player.togglePlayback() {
    if (playWhenReady && playbackState != Player.STATE_ENDED && playerError == null) {
        pause()
    } else if (mediaItemCount > 0) {
        if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
        if (playbackState == Player.STATE_IDLE || playerError != null) prepare()
        play()
    }
}

internal fun Player.skipForward() {
    if (mediaItemCount == 0) return
    val needsPrepare = playerError != null
    if (hasNextMediaItem()) seekToNextMediaItem() else seekTo(0L)
    if (needsPrepare) prepare()
}

internal fun Player.skipBackward() {
    if (mediaItemCount == 0) return
    val needsPrepare = playerError != null
    if (currentPosition > RESTART_THRESHOLD_MS || !hasPreviousMediaItem()) {
        seekTo(0L)
    } else {
        seekToPreviousMediaItem()
    }
    if (needsPrepare) prepare()
}

private const val RESTART_THRESHOLD_MS = 3_000L
