package com.jeiel85.badasugi.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.ui.theme.bd
import com.jeiel85.badasugi.ui.theme.paper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 숫자(시각 · 타이머 · 크기)는 고정폭 숫자 */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

/**
 * 가위선 (DESIGN.md): 종이띠의 오른쪽 끝을 비스듬히 자른 모양 — 이름표 · 녹음 자리에만 쓴다.
 * 오른쪽에서 왼쪽으로 쓰는 말에서도 모양은 같다(앱은 한국어만 쓴다)
 */
class CutShape(private val cut: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val c = with(density) { cut.toPx() }.coerceAtMost(size.width)
        return Outline.Generic(Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width - c, size.height)
            lineTo(0f, size.height)
            close()
        })
    }
}

/** 화자 이름표: 그 사람의 색종이 위에 이름 */
@Composable
fun SpeakerTag(name: String, no: Int?, modifier: Modifier = Modifier) {
    val p = bd.paper(no)
    Text(
        name,
        style = MaterialTheme.typography.labelLarge, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(CutShape(7.dp)).background(p.color).padding(start = 9.dp, end = 17.dp, top = 3.dp, bottom = 3.dp),
    )
}

/** 카드: 그림자 · 테두리 없이 흰 종이 + 10dp 모서리 */
@Composable
fun BdCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier, shape = shape, color = bd.surface, contentColor = bd.text) {
            Column(Modifier.padding(16.dp), content = content)
        }
    } else {
        Surface(modifier = modifier, shape = shape, color = bd.surface, contentColor = bd.text) {
            Column(Modifier.padding(16.dp), content = content)
        }
    }
}

@Composable
fun BdIcon(@DrawableRes res: Int, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = bd.text2, size: Dp = 20.dp) {
    Icon(painterResource(res), contentDescription, modifier.size(size), tint = tint)
}

@Composable
fun IconAction(@DrawableRes res: Int, label: String, onClick: () -> Unit, enabled: Boolean = true, tint: Color = bd.text2) {
    IconButton(onClick = onClick, enabled = enabled) {
        BdIcon(res, label, tint = if (enabled) tint else bd.muted.copy(alpha = 0.5f))
    }
}

private val ButtonShape = RoundedCornerShape(8.dp)

/** 주 버튼 — 한 자리에 하나만 */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        shape = ButtonShape,
        colors = ButtonDefaults.buttonColors(containerColor = bd.accent),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) { Text(text) }
}

/** 보조 버튼(테두리만) */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier,
        shape = ButtonShape,
        border = BorderStroke(1.dp, bd.lineStrong),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) bd.rec else bd.text),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(text) }
}

/** 글자만 있는 버튼. [flush] 면 글자가 윗줄 글의 왼쪽 끝에 맞는다(누르는 자리는 그대로 넓다) */
@Composable
fun QuietButton(text: String, onClick: () -> Unit, danger: Boolean = false, enabled: Boolean = true, flush: Boolean = false) {
    TextButton(
        onClick = onClick, enabled = enabled,
        modifier = if (flush) Modifier.offset(x = (-12).dp).defaultMinSize(minWidth = 1.dp) else Modifier,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) { Text(text, color = if (danger) bd.rec else bd.accent) }
}

/**
 * 녹음 자리 (DESIGN.md): 화면 왼쪽 끝에서 나온 종이띠. 쉴 때는 accent 바탕, 녹음 중은 빨간 종이, 잠시 멈추면 노란 종이.
 * 안에 무엇을 둘지는 [content] 가 정한다
 */
@Composable
fun RecordSlab(
    color: Color, ink: Color, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .height(72.dp)
            .clip(CutShape(20.dp))
            .background(color)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label }
            .padding(start = 20.dp, end = 36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { CompositionLocalProvider(LocalContentColor provides ink) { content() } }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.headlineSmall, color = bd.text, modifier = modifier.padding(bottom = 8.dp, top = 8.dp))
}

@Composable
fun ProgressLine(pct: Int?, modifier: Modifier = Modifier) {
    if (pct == null) {
        LinearProgressIndicator(modifier.fillMaxWidth().height(6.dp), color = bd.accent, trackColor = bd.lineStrong, strokeCap = StrokeCap.Butt)
    } else {
        LinearProgressIndicator(
            progress = { pct.coerceIn(0, 100) / 100f },
            modifier = modifier.fillMaxWidth().height(6.dp),
            color = bd.accent, trackColor = bd.lineStrong, strokeCap = StrokeCap.Butt,
            drawStopIndicator = {},
        )
    }
}

/** 녹음 상태 글 */
@Composable
fun StateText(r: Recording) {
    val (text, color) = when (r.state) {
        RecordingState.RECORDED -> "녹음만 있어요" to bd.muted
        RecordingState.TRANSCRIBING -> "받아 적는 중 ${r.progress}%" to bd.accent
        RecordingState.SENDING -> (if (r.message != null) "PC 를 기다려요" else "PC 로 보내는 중 ${r.progress}%") to bd.accent
        RecordingState.SENT_TO_PC -> (if (r.progress > 0) "PC 가 받아 적는 중 ${r.progress}%" else "PC 로 보냈어요") to bd.accent
        RecordingState.DONE -> "다 됐어요" to bd.ok
        RecordingState.FAILED -> "안 됐어요" to bd.rec
    }
    Text(text, style = MaterialTheme.typography.labelMedium.merge(Tabular), color = color)
}

@Composable
fun Gap(h: Dp = 12.dp) = Spacer(Modifier.height(h))

@Composable
fun HGap(w: Dp = 8.dp) = Spacer(Modifier.width(w))

fun fmtClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

fun fmtDuration(ms: Long): String {
    val totalMin = ms / 60_000
    val sec = ms / 1000 % 60
    return when {
        totalMin >= 60 -> "${totalMin / 60}시간 ${totalMin % 60}분"
        totalMin > 0 -> "${totalMin}분 ${sec}초"
        else -> "${sec}초"
    }
}

fun fmtDate(at: Long): String = SimpleDateFormat("M월 d일 (E) a h:mm", Locale.KOREAN).format(Date(at))

fun fmtTime(at: Long): String = SimpleDateFormat("a h:mm", Locale.KOREAN).format(Date(at))

/** 목록의 날짜 묶음 머리: "오늘" · "어제" · "12월 5일 (금)" (올해가 아니면 연도도) */
fun dayLabel(at: Long, now: Long = System.currentTimeMillis()): String {
    val cal = java.util.Calendar.getInstance()
    fun dayIndex(t: Long): Long {
        cal.timeInMillis = t
        return cal.get(java.util.Calendar.YEAR) * 1000L + cal.get(java.util.Calendar.DAY_OF_YEAR)
    }
    cal.timeInMillis = now
    val thisYear = cal.get(java.util.Calendar.YEAR)
    val today = dayIndex(now)
    cal.timeInMillis = now
    cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
    val yesterday = dayIndex(cal.timeInMillis)
    val d = dayIndex(at)
    return when (d) {
        today -> "오늘"
        yesterday -> "어제"
        else -> {
            cal.timeInMillis = at
            val pattern = if (cal.get(java.util.Calendar.YEAR) == thisYear) "M월 d일 (E)" else "yyyy년 M월 d일 (E)"
            SimpleDateFormat(pattern, Locale.KOREAN).format(Date(at))
        }
    }
}

/**
 * 녹음 제목에서 PC 의 AI 가 붙인 부분: "12월 8일 오후 3:00 녹음 - 주간 보고" → "주간 보고".
 * 날짜만 있는 자동 제목이면 null (목록은 날짜를 따로 보여 준다)
 */
fun aiTitle(title: String): String? {
    val m = AUTO_TITLE.find(title.trim()) ?: return title.trim().ifEmpty { null }
    return title.trim().substring(m.range.last + 1).trim().ifEmpty { null }
}

private val AUTO_TITLE = Regex("^\\d{1,2}월 \\d{1,2}일 (오전|오후) \\d{1,2}[:∶]?\\d{2} 녹음(\\s*-\\s*)?")

fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
    b >= 1_000_000 -> "%.0f MB".format(b / 1e6)
    else -> "%.0f KB".format(b / 1e3)
}



/** 화면 머리: 뒤로(있으면) · 제목 · 오른쪽 동작들. 상태 표시줄 아래에 놓인다 */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconAction(R.drawable.ic_back, "뒤로", onBack, tint = bd.text) else HGap(16.dp)
        Text(
            title,
            style = if (onBack != null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineMedium,
            color = bd.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}