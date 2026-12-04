package top.geek_studio.chenlongcould.musicplayer.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp

enum class PlayerGlyph { PLAY, PAUSE, PREVIOUS, NEXT, SHUFFLE, REPEAT, SEARCH }

/** Small vector controls keep rendering consistent across Android fonts and OEMs. */
@Composable
fun PlayerGlyph(
    glyph: PlayerGlyph,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Canvas(modifier.size(24.dp)) {
        withTransform({ scale(size.width / 24f, size.height / 24f, Offset.Zero) }) {
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
                drawLine(tint, Offset(x1, y1), Offset(x2, y2), 1.8f, StrokeCap.Round)
            }
            fun triangle(left: Float, right: Float) {
                drawPath(Path().apply {
                    moveTo(left, 5f); lineTo(right, 12f); lineTo(left, 19f); close()
                }, tint)
            }
            when (glyph) {
                PlayerGlyph.PLAY -> triangle(7f, 19f)
                PlayerGlyph.PAUSE -> {
                    drawRect(tint, Offset(6f, 5f), Size(4f, 14f))
                    drawRect(tint, Offset(14f, 5f), Size(4f, 14f))
                }
                PlayerGlyph.NEXT -> { triangle(5f, 16f); line(19f, 5f, 19f, 19f) }
                PlayerGlyph.PREVIOUS -> { triangle(19f, 8f); line(5f, 5f, 5f, 19f) }
                PlayerGlyph.SHUFFLE -> {
                    line(3f, 6f, 6f, 6f); line(6f, 6f, 18f, 18f); line(18f, 18f, 21f, 18f)
                    line(3f, 18f, 6f, 18f); line(6f, 18f, 10f, 14f)
                    line(14f, 10f, 18f, 6f); line(18f, 6f, 21f, 6f)
                    line(18f, 3f, 21f, 6f); line(21f, 6f, 18f, 9f)
                    line(18f, 15f, 21f, 18f); line(21f, 18f, 18f, 21f)
                }
                PlayerGlyph.REPEAT -> {
                    drawPath(Path().apply {
                        moveTo(5f, 11f); lineTo(5f, 7f); lineTo(20f, 7f)
                        moveTo(19f, 13f); lineTo(19f, 17f); lineTo(4f, 17f)
                    }, tint, style = Stroke(1.8f, cap = StrokeCap.Round))
                    line(17f, 4f, 20f, 7f); line(20f, 7f, 17f, 10f)
                    line(7f, 14f, 4f, 17f); line(4f, 17f, 7f, 20f)
                }
                PlayerGlyph.SEARCH -> {
                    drawCircle(tint, 6f, Offset(10f, 10f), style = Stroke(1.8f))
                    line(14.5f, 14.5f, 20f, 20f)
                }
            }
        }
    }
}
