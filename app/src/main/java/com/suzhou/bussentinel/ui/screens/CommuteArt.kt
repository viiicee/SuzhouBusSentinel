package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import com.suzhou.bussentinel.ui.theme.*

/** A small vector diagram of the morning commute past Suzhou's Gate of the Orient. */
@Composable
internal fun CommuteArt(modifier: Modifier) {
    val dark = isSystemInDarkTheme()
    val pale = if (dark) Color(0xFF162B4C) else Color(0xFFEAF2FF)
    val outline = if (dark) Color(0xFF5581BE) else Color(0xFFA5C5F0)
    val building = if (dark) Color(0xFF214066) else Color(0xFFD4E6FC)
    Canvas(modifier) {
        val ratio = size.width / 340f
        withTransform({ scale(ratio, ratio, Offset.Zero) }) {
            fun block(x: Float, y: Float, w: Float, h: Float, r: Float, c: Color) =
                drawRoundRect(c, Offset(x, y), Size(w, h), CornerRadius(r))
            fun line(x: Float, y: Float, x2: Float, y2: Float, c: Color, w: Float = 2f) =
                drawLine(c, Offset(x, y), Offset(x2, y2), w, StrokeCap.Round)
            drawCircle(pale, 88f, Offset(168f, 102f))
            drawCircle(Color(0xFFFFCA68), 17f, Offset(222f, 46f))
            for ((x, h) in listOf(45f to 31f, 70f to 57f, 99f to 48f, 174f to 43f,
                198f to 64f, 226f to 36f, 259f to 23f)) {
                block(x, 142f - h, 21f, h, 3f, building)
                line(x + 6, 149f - h, x + 6, 154f - h, outline)
                line(x + 13, 149f - h, x + 13, 154f - h, outline)
            }
            val gate = Path().apply {
                moveTo(102f, 142f); lineTo(112f, 45f)
                quadraticTo(114f, 29f, 135f, 29f); quadraticTo(156f, 29f, 158f, 45f)
                lineTo(168f, 142f); lineTo(145f, 142f)
                quadraticTo(150f, 60f, 135f, 60f); quadraticTo(120f, 60f, 125f, 142f); close()
            }
            drawPath(gate, building)
            drawPath(gate, outline, style = Stroke(width = 1.8f, join = StrokeJoin.Round))
            line(119f, 44f, 114f, 108f, outline)
            line(151f, 44f, 156f, 108f, outline)
            line(19f, 143f, 315f, 143f, outline)
            line(35f, 153f, 65f, 153f, outline)
            line(272f, 153f, 302f, 153f, outline)
            line(284f, 161f, 293f, 161f, outline)
            val route = Path().apply {
                moveTo(70f, 141f); lineTo(70f, 150f); quadraticTo(70f, 169f, 88f, 169f)
                lineTo(241f, 169f); quadraticTo(265f, 169f, 265f, 146f); lineTo(265f, 97f)
            }
            drawPath(route, if (dark) Color(0xFF6799ED) else Color(0xFF73A8FC),
                style = Stroke(width = 3f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 7f))))
            for (point in listOf(Offset(70f, 141f), Offset(112f, 169f), Offset(228f, 169f))) {
                drawCircle(TransitBlue, 6.6f, point)
                drawCircle(Color.White, 3.5f, point)
            }
            val pin = Path().apply {
                moveTo(265f, 104f); cubicTo(258f, 96f, 244f, 85f, 244f, 73f)
                cubicTo(244f, 46f, 286f, 46f, 286f, 73f)
                cubicTo(286f, 85f, 272f, 96f, 265f, 104f)
            }
            drawPath(pin, Emerald)
            drawCircle(Color.White, 7.5f, Offset(265f, 73f))
            val deep = Color(0xFF15366B)
            block(129f, 141f, 86f, 13f, 6f, deep)
            block(136f, 148f, 15f, 12f, 4f, deep)
            block(193f, 148f, 15f, 12f, 4f, deep)
            block(119f, 94f, 106f, 23f, 5f, deep)
            block(127f, 71f, 90f, 79f, 15f, TransitBlue)
            block(133f, 89f, 78f, 37f, 7f, deep)
            block(151f, 78f, 42f, 5f, 3f, Color.White)
            block(135f, 134f, 15f, 7f, 3.5f, Color.White)
            block(194f, 134f, 15f, 7f, 3.5f, Color.White)
            block(161f, 138f, 22f, 3f, 2f, Color(0xFF80AEFC))
            line(161f, 94f, 142f, 120f, Color(0xFF345891), 5f)
            line(171f, 94f, 152f, 120f, Color(0xFF345891), 2f)
            line(63f, 59f, 82f, 59f, outline, 3f)
            line(74f, 51f, 96f, 51f, outline, 3f)
        }
    }
}
