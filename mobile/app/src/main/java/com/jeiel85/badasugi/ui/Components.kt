package com.jeiel85.badasugi.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.ui.theme.bd
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 숫자(시각 · 타이머 · 크기)는 고정폭 숫자 */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

/** 카드: 그림자 없이 1dp 테두리 + 12dp 모서리 */
@Composable
fun BdCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val border = BorderStroke(1.dp, bd.lineStrong)
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier, shape = shape, color = bd.surface, contentColor = bd.text, border = border) {
            Column(Modifier.padding(16.dp), content = content)
        }
    } else {
        Surface(modifier = modifier, shape = shape, color = bd.surface, contentColor = bd.text, border = border) {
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

/** 주 버튼(포인트색) */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        shape = RoundedCornerShape(9.dp),
        colors = ButtonDefaults.buttonColors(containerColor = bd.accent),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) { Text(text) }
}

/** 보조 버튼(테두리) */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier,
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, bd.lineStrong),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) bd.rec else bd.text),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(text) }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, danger: Boolean = false, enabled: Boolean = true) {
    TextButton(onClick = onClick, enabled = enabled) { Text(text, color = if (danger) bd.rec else bd.accent) }
}

/**
 * 녹음 버튼 (DESIGN.md): 지름 72dp, 그림자 없음.
 * 쉴 때 글자색 바탕 + 바탕색 마이크, 녹음 중 빨강 바탕 + 흰 정지 사각형.
 */
@Composable
fun RecordButton(recording: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = if (recording) "녹음 멈추기" else "녹음하기"
    Box(
        modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(if (recording) bd.rec else bd.text)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (recording) {
            Box(Modifier.size(22.dp).clip(RoundedCornerShape(4.dp)).background(Color.White))
        } else {
            Icon(painterResource(R.drawable.ic_mic), null, Modifier.size(30.dp), tint = bd.bg)
        }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = bd.muted, modifier = modifier.padding(start = 4.dp, bottom = 8.dp, top = 4.dp))
}

/** 코멘트 · 요약 상자: sunken 바탕 + 왼쪽 2dp 안쪽 선 */
@Composable
fun NoteBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(10.dp))
            .background(bd.sunken),
    ) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(bd.lineStrong))
        Column(Modifier.padding(14.dp), content = content)
    }
}

@Composable
fun ProgressLine(pct: Int?, modifier: Modifier = Modifier) {
    if (pct == null) {
        LinearProgressIndicator(modifier.fillMaxWidth().height(3.dp), color = bd.accent, trackColor = bd.sunken, strokeCap = StrokeCap.Round)
    } else {
        LinearProgressIndicator(
            progress = { pct.coerceIn(0, 100) / 100f },
            modifier = modifier.fillMaxWidth().height(3.dp),
            color = bd.accent, trackColor = bd.sunken, strokeCap = StrokeCap.Round,
            drawStopIndicator = {},
        )
    }
}

/** 녹음 상태 글 — 색은 회색 단계, 실패만 빨강 */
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
    Text(text, style = androidx.compose.material3.MaterialTheme.typography.labelMedium.merge(Tabular), color = color)
}

@Composable
fun SpeakerDot(color: Color) {
    Box(Modifier.size(6.dp).clip(CircleShape).background(color))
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
            style = if (onBack != null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            color = bd.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}