package com.jeiel85.badasugi.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.jeiel85.badasugi.ui.theme.bd

// 그림 '소리가 글이 된다': 선 종이띠(소리)가 오른쪽에서 누워 글줄이 된다.
// PC 앱 첫 화면(ui/index.html 의 .strips)과 같은 그림 — 400 × 128 좌표
private val BLUE = Color(0xFF2B63F0)
private val ORANGE = Color(0xFFFF7A2F)
private val PINK = Color(0xFFFF9CC2)
private val LIME = Color(0xFF8CCB3F)
private val YELLOW = Color(0xFFFFD84A)

private data class Bar(val x: Float, val h: Float, val color: Color, val angle: Float)
private data class Line(val x: Float, val y: Float, val w: Float)

private const val W = 400f
private const val H = 128f
private const val BAR_W = 7f
private const val LINE_H = 17.3f
private const val LINE_CUT = 5.5f

private val bars = listOf(
    Bar(0.0f, 38.4f, BLUE, 0f), Bar(11.0f, 77.4f, BLUE, 0f), Bar(22.0f, 83.0f, BLUE, 0f), Bar(33.0f, 47.1f, BLUE, 0f),
    Bar(44.0f, 41.8f, BLUE, 0f), Bar(55.0f, 59.1f, ORANGE, 0f), Bar(66.0f, 78.4f, ORANGE, 0f), Bar(77.0f, 73.4f, ORANGE, 0f),
    Bar(88.0f, 51.8f, ORANGE, 0f), Bar(99.0f, 105.3f, ORANGE, 0f), Bar(110.0f, 102.9f, ORANGE, 0f), Bar(121.0f, 61.5f, PINK, 0f),
    Bar(132.0f, 57.2f, PINK, 0f), Bar(143.0f, 71.6f, PINK, 0f), Bar(154.0f, 41.0f, PINK, 0f), Bar(165.0f, 42.0f, PINK, 5f),
    Bar(176.0f, 60.7f, LIME, 14f), Bar(187.0f, 100.5f, LIME, 26f), Bar(198.0f, 98.9f, LIME, 40f), Bar(209.0f, 53.3f, LIME, 56f),
)
private val lines = listOf(Line(303.4f, 4.7f, 90.8f), Line(303.4f, 35.5f, 75.4f), Line(303.4f, 66.4f, 87.0f), Line(303.4f, 97.2f, 50.3f))

@Composable
fun Strips(modifier: Modifier = Modifier) {
    Canvas(modifier.aspectRatio(W / H)) {
        val k = size.width / W
        bars.forEach { b ->
            rotate(b.angle, pivot = Offset((b.x + BAR_W) * k, H * k)) {
                drawRect(b.color, Offset(b.x * k, (H - b.h) * k), Size(BAR_W * k, b.h * k))
            }
        }
        lines.forEachIndexed { i, l ->
            val p = Path().apply {
                moveTo(l.x * k, l.y * k)
                relativeLineTo(l.w * k, 0f)
                relativeLineTo(-LINE_CUT * k, LINE_H * k)
                relativeLineTo(-(l.w - LINE_CUT) * k, 0f)
                close()
            }
            drawPath(p, if (i == 0) YELLOW else Color.White)
        }
    }
}

/** 아직 녹음이 없는 첫 화면: 칠판 위의 한마디와 그림 */
@Composable
fun Board(headline: String, note: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bd.board)) {
        Text(headline, style = MaterialTheme.typography.displaySmall, color = Color.White, modifier = Modifier.padding(start = 20.dp, top = 22.dp, end = 20.dp))
        Gap(8.dp)
        Text(note, style = MaterialTheme.typography.bodyMedium, color = Color.White, modifier = Modifier.padding(horizontal = 20.dp))
        Gap(22.dp)
        Strips(Modifier.fillMaxWidth())
    }
}
