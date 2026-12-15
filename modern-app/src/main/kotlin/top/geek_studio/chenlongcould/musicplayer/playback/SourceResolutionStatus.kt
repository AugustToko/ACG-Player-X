package top.geek_studio.chenlongcould.musicplayer.playback

internal data class SourceResolutionStatus(
    val playbackKey: String,
    val mediaId: String,
    val requestId: Long,
    val resolved: Boolean,
    val preview: Boolean = false,
    val error: String? = null,
)

/** A completion can reach the main looper before the start signal from another loader thread. */
internal fun SourceResolutionStatus.supersedes(previous: SourceResolutionStatus?): Boolean =
    previous == null || requestId > previous.requestId ||
        (requestId == previous.requestId && resolved && !previous.resolved)
