package ai.venice.goldeneyes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class Ic { SHIELD, PLAY, CODE, GHOST, GEAR, INFO, LINK, TARGET, BOX }

/** Hand drawn, one stroke weight throughout, so nothing has to be shipped as an asset. */
@Composable
fun Ic(kind: Ic, color: Color, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w / 24f
        val st = Stroke(width = 1.7f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)

        fun p(block: Path.() -> Unit) {
            drawPath(Path().apply(block), color, style = st)
        }

        when (kind) {
            Ic.SHIELD -> {
                p {
                    moveTo(12 * s, 3.2f * s)
                    lineTo(20 * s, 6 * s)
                    lineTo(20 * s, 12 * s)
                    cubicTo(20 * s, 16.4f * s, 16.7f * s, 19.4f * s, 12 * s, 20.8f * s)
                    cubicTo(7.3f * s, 19.4f * s, 4 * s, 16.4f * s, 4 * s, 12 * s)
                    lineTo(4 * s, 6 * s)
                    close()
                }
                p {
                    moveTo(8.7f * s, 12.2f * s)
                    lineTo(11 * s, 14.5f * s)
                    lineTo(15.3f * s, 9.9f * s)
                }
            }
            Ic.PLAY -> p {
                moveTo(8.5f * s, 5.5f * s)
                lineTo(18 * s, 12 * s)
                lineTo(8.5f * s, 18.5f * s)
                close()
            }
            Ic.CODE -> {
                p {
                    moveTo(9 * s, 8 * s)
                    lineTo(5 * s, 12 * s)
                    lineTo(9 * s, 16 * s)
                }
                p {
                    moveTo(15 * s, 8 * s)
                    lineTo(19 * s, 12 * s)
                    lineTo(15 * s, 16 * s)
                }
            }
            Ic.GHOST -> {
                p {
                    moveTo(12 * s, 3.5f * s)
                    cubicTo(16 * s, 3.5f * s, 19 * s, 6.1f * s, 19 * s, 9.9f * s)
                    cubicTo(19 * s, 12.3f * s, 17.8f * s, 13.8f * s, 16.4f * s, 14.7f * s)
                    cubicTo(15.4f * s, 15.4f * s, 15 * s, 16.1f * s, 15 * s, 17.2f * s)
                    lineTo(15 * s, 18.5f * s)
                    lineTo(9 * s, 18.5f * s)
                    lineTo(9 * s, 17.2f * s)
                    cubicTo(9 * s, 16.1f * s, 8.6f * s, 15.4f * s, 7.6f * s, 14.7f * s)
                    cubicTo(6.2f * s, 13.8f * s, 5 * s, 12.3f * s, 5 * s, 9.9f * s)
                    cubicTo(5 * s, 6.1f * s, 8 * s, 3.5f * s, 12 * s, 3.5f * s)
                    close()
                }
                p {
                    moveTo(9.5f * s, 20.5f * s)
                    lineTo(14.5f * s, 20.5f * s)
                }
            }
            Ic.GEAR -> {
                drawCircle(color, radius = 3f * s, center = Offset(w / 2, h / 2), style = st)
                for (i in 0 until 8) {
                    val a = i * Math.PI / 4.0
                    val x1 = (12 + Math.cos(a) * 6.2).toFloat() * s
                    val y1 = (12 + Math.sin(a) * 6.2).toFloat() * s
                    val x2 = (12 + Math.cos(a) * 8.6).toFloat() * s
                    val y2 = (12 + Math.sin(a) * 8.6).toFloat() * s
                    drawLine(color, Offset(x1, y1), Offset(x2, y2), st.width, StrokeCap.Round)
                }
            }
            Ic.INFO -> {
                drawCircle(color, radius = 9f * s, center = Offset(w / 2, h / 2), style = st)
                drawLine(color, Offset(12 * s, 10.8f * s), Offset(12 * s, 16 * s), st.width, StrokeCap.Round)
                drawCircle(color, radius = 1f * s, center = Offset(12 * s, 8 * s))
            }
            Ic.BOX -> {
                p {
                    moveTo(12 * s, 3.2f * s)
                    lineTo(20 * s, 7.6f * s)
                    lineTo(20 * s, 16.4f * s)
                    lineTo(12 * s, 20.8f * s)
                    lineTo(4 * s, 16.4f * s)
                    lineTo(4 * s, 7.6f * s)
                    close()
                }
                p {
                    moveTo(4 * s, 7.6f * s)
                    lineTo(12 * s, 12 * s)
                    lineTo(20 * s, 7.6f * s)
                }
                p {
                    moveTo(12 * s, 12 * s)
                    lineTo(12 * s, 20.8f * s)
                }
            }
            Ic.TARGET -> {
                drawCircle(color, radius = 6.5f * s, center = Offset(w / 2, h / 2), style = st)
                drawCircle(color, radius = 1.6f * s, center = Offset(w / 2, h / 2), style = st)
                drawLine(color, Offset(12 * s, 3 * s), Offset(12 * s, 6.2f * s), st.width, StrokeCap.Round)
                drawLine(color, Offset(12 * s, 17.8f * s), Offset(12 * s, 21 * s), st.width, StrokeCap.Round)
                drawLine(color, Offset(3 * s, 12 * s), Offset(6.2f * s, 12 * s), st.width, StrokeCap.Round)
                drawLine(color, Offset(17.8f * s, 12 * s), Offset(21 * s, 12 * s), st.width, StrokeCap.Round)
            }
            Ic.LINK -> {
                p {
                    moveTo(10 * s, 14 * s)
                    lineTo(14 * s, 10 * s)
                }
                p {
                    moveTo(8.6f * s, 11.4f * s)
                    lineTo(6.4f * s, 13.6f * s)
                    cubicTo(5.1f * s, 14.9f * s, 5.1f * s, 17 * s, 6.4f * s, 18.3f * s)
                    cubicTo(7.7f * s, 19.6f * s, 9.8f * s, 19.6f * s, 11.1f * s, 18.3f * s)
                    lineTo(13.3f * s, 16.1f * s)
                }
                p {
                    moveTo(15.4f * s, 12.6f * s)
                    lineTo(17.6f * s, 10.4f * s)
                    cubicTo(18.9f * s, 9.1f * s, 18.9f * s, 7 * s, 17.6f * s, 5.7f * s)
                    cubicTo(16.3f * s, 4.4f * s, 14.2f * s, 4.4f * s, 12.9f * s, 5.7f * s)
                    lineTo(10.7f * s, 7.9f * s)
                }
            }
        }
    }
}
