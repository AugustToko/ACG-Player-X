package top.geek_studio.chenlongcould.musicplayer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import top.geek_studio.chenlongcould.musicplayer.playback.PlaybackUiState

@Composable
fun ArtworkPlaceholder(
    seed: Long,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    glyphSize: Int = 48,
) {
    val palettes =
        listOf(
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.secondaryContainer,
        )
    val pair = palettes[Math.floorMod(seed, palettes.size.toLong()).toInt()]

    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(cornerRadius))
                .background(Brush.linearGradient(listOf(pair.first, pair.second))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "♫",
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            fontSize = glyphSize.sp,
            fontWeight = FontWeight.Black,
        )
    }
}

@Composable
fun MiniPlayer(
    playback: PlaybackUiState,
    onOpenPlayer: () -> Unit,
    onPlayPause: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showPause = playback.playWhenReady && !playback.isEnded && playback.errorMessage == null
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClickLabel = "打开播放详情", onClick = onOpenPlayer),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkImage(
                    artworkUri = playback.artworkUri,
                    fallbackUri = playback.mediaUri,
                    seed = playback.mediaId?.hashCode()?.toLong() ?: 0L,
                    modifier = Modifier.size(48.dp),
                    cornerRadius = 10.dp,
                    glyphSize = 24,
                    requestSize = 96.dp,
                    contentDescription = null,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = playback.title.ifBlank { "准备播放" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            playback.errorMessage != null -> "播放遇到问题，点击播放重试"
                            playback.isBuffering -> "正在缓冲…"
                            playback.isPreview -> "试听 · ${playback.artist}"
                            else -> playback.artist.ifBlank { "ACG Player X" }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playback.errorMessage != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (playback.isBuffering) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                FilledIconButton(
                    onClick = onPlayPause,
                    modifier = Modifier.size(48.dp).semantics {
                        contentDescription = if (showPause) "暂停" else "播放"
                    },
                ) {
                    PlayerGlyph(
                        if (showPause) PlayerGlyph.PAUSE else PlayerGlyph.PLAY,
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
            if (playback.durationMs > 0L) {
                LinearProgressIndicator(
                    progress = { (playback.positionMs.toFloat() / playback.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PlaybackControls(
    playback: PlaybackUiState,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showPause = playback.playWhenReady && !playback.isEnded && playback.errorMessage == null
    val repeatLabel = when (playback.repeatMode) {
        Player.REPEAT_MODE_ONE -> "单曲"
        Player.REPEAT_MODE_ALL -> "循环"
        else -> "顺序"
    }
    Row(
        modifier = modifier.fillMaxWidth().semantics { testTagsAsResourceId = true },
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeButton(
            glyph = PlayerGlyph.SHUFFLE,
            label = "随机",
            description = "随机播放",
            tag = "playback_shuffle",
            active = playback.shuffleEnabled,
            onClick = onShuffle,
        )
        IconButton(
            onClick = onPrevious,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "上一首" },
        ) { PlayerGlyph(PlayerGlyph.PREVIOUS) }
        FilledIconButton(
            onClick = onPlayPause,
            modifier = Modifier.size(72.dp).semantics {
                contentDescription = if (showPause) "暂停" else "播放"
            },
        ) {
            PlayerGlyph(
                if (showPause) PlayerGlyph.PAUSE else PlayerGlyph.PLAY,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
        IconButton(
            onClick = onNext,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "下一首" },
        ) { PlayerGlyph(PlayerGlyph.NEXT) }
        ModeButton(
            glyph = PlayerGlyph.REPEAT,
            label = repeatLabel,
            description = "切换循环模式",
            tag = "playback_repeat",
            active = playback.repeatMode != Player.REPEAT_MODE_OFF,
            onClick = onRepeat,
        )
    }
}

@Composable
private fun ModeButton(
    glyph: PlayerGlyph,
    label: String,
    description: String,
    tag: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier =
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .size(56.dp)
                .semantics {
                    testTag = tag
                    contentDescription = description
                    stateDescription = if (glyph == PlayerGlyph.SHUFFLE) {
                        if (active) "已开启" else "已关闭"
                    } else label
                },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PlayerGlyph(glyph, tint = tint)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
        )
    }
}

fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds / 60L) % 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
        else "$minutes:${seconds.toString().padStart(2, '0')}"
}
