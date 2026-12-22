package com.jeiel85.badasugi.ui.record

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.record.RecorderState
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.BdIcon
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.HGap
import com.jeiel85.badasugi.ui.IconAction
import com.jeiel85.badasugi.ui.Tabular
import com.jeiel85.badasugi.ui.fmtClock
import com.jeiel85.badasugi.ui.fmtTime
import com.jeiel85.badasugi.ui.home.AutoSend
import com.jeiel85.badasugi.ui.home.AutoSendLine
import com.jeiel85.badasugi.ui.home.autoSendFor
import com.jeiel85.badasugi.ui.theme.bd
import kotlinx.coroutines.delay

/** 파형에 보이는 막대 수 (가운데 선 왼쪽 = 지난 소리) */
private const val BARS = 36

/**
 * 녹음 중 화면: 큰 시계 · 소리 파형 · 중요 표시 · 잠시 멈춤 · 끝내기.
 * 아래로 접으면(뒤로) 처음 화면으로 돌아가고 녹음은 이어진다
 */
@Composable
fun RecordingScreen(c: AppContainer, rec: RecorderState.Recording, onCollapse: () -> Unit) {
    val context = LocalContext.current
    val settings by c.settings.flow.collectAsState()
    val links by c.pc.links.collectAsState()
    val kinds by c.pc.kinds.collectAsState()
    val routes by c.pc.routes.collectAsState()
    val defaultPc by c.pc.defaultId.collectAsState()
    val auto = autoSendFor(settings.afterRecord, links, kinds, settings.lastTemplate, settings.lastTemplateName, routes, defaultPc)

    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val levels = remember(rec.id) { mutableStateListOf<Float>() }
    LaunchedEffect(rec.id) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            val st = c.recorder.state.value as? RecorderState.Recording
            if (st != null && !st.paused) {
                levels.add(c.recorder.level.value)
                if (levels.size > BARS) levels.removeAt(0)
            }
            delay(100)
        }
    }
    BackHandler(onBack = onCollapse)

    val startedWall = remember(rec.id) { System.currentTimeMillis() - (SystemClock.elapsedRealtime() - rec.startedAtElapsed) }
    val after = when (settings.afterRecord) {
        AfterRecord.ASK -> "어떻게 받아 적을지 물어봐요"
        AfterRecord.PHONE -> if (remember(settings) { c.phoneProblem() } == null) "휴대폰에서 받아 적어요" else "휴대폰에서 받아 적을 준비가 안 돼 물어봐요"
        AfterRecord.PC -> if (links.isEmpty()) "연결한 PC 가 없어 물어봐요" else "${auto?.pcLabel ?: "PC"} 로 보내 받아 적어요"
    }
    RecordingContent(
        rec, startedWall, rec.elapsed(now), levels, after, auto,
        onKind = c::chooseKind, onMark = { c.recorder.mark() },
        onStop = { c.recorder.stop(context) }, onTogglePause = { c.recorder.togglePause(context) },
        onCollapse = onCollapse,
    )
}

/** 녹음 중 화면의 모양 — 상태는 [RecordingScreen] 이 모아 넘긴다 (미리보기에서도 쓴다) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordingContent(
    rec: RecorderState.Recording, startedWall: Long, elapsed: Long, levels: List<Float>, after: String, auto: AutoSend?,
    onKind: (String, String) -> Unit, onMark: () -> Unit, onStop: () -> Unit, onTogglePause: () -> Unit, onCollapse: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = bd.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(R.drawable.ic_chevron_down, "목록으로 (녹음은 이어져요)", onCollapse, tint = bd.text2)
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (rec.paused) bd.muted else bd.rec))
                HGap(6.dp)
                Text(
                    if (rec.paused) "잠시 멈춤" else "녹음 중",
                    style = MaterialTheme.typography.labelLarge, color = if (rec.paused) bd.text2 else bd.rec,
                )
                HGap(16.dp)
            }
            Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${fmtTime(startedWall)} 녹음", style = MaterialTheme.typography.bodyLarge, color = bd.text2)
                Gap(4.dp)
                Text(
                    fmtClock(elapsed),
                    style = MaterialTheme.typography.displayMedium.merge(Tabular).copy(fontWeight = FontWeight.Light, fontSize = 60.sp),
                    color = if (rec.paused) bd.muted else bd.text,
                    modifier = Modifier.semantics { contentDescription = "녹음 시간 ${fmtClock(elapsed)}" },
                )
            }
            Gap(20.dp)
            Waveform(levels, paused = rec.paused, modifier = Modifier.fillMaxWidth().height(140.dp))
            // 중요 표시가 많아져도 아래 '끝나면' 카드와 버튼이 밀려나지 않게 남는 칸 안에서만 넘겨 본다
            val marksScroll = rememberScrollState()
            LaunchedEffect(rec.marks.size) { marksScroll.animateScrollTo(marksScroll.maxValue) }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(marksScroll)) {
                if (rec.marks.isNotEmpty()) {
                    Gap(12.dp)
                    FlowRow(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rec.marks.forEach { m ->
                            Row(
                                Modifier.clip(RoundedCornerShape(999.dp)).background(bd.warn.copy(alpha = 0.12f))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BdIcon(R.drawable.ic_star_filled, null, tint = bd.warn, size = 13.dp)
                                HGap(6.dp)
                                Text(fmtClock(m), style = MaterialTheme.typography.labelMedium.merge(Tabular), color = bd.warn)
                            }
                        }
                    }
                }
            }
            BdCard(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                Text("끝나면", style = MaterialTheme.typography.labelMedium, color = bd.muted)
                Gap(2.dp)
                Text(after, style = MaterialTheme.typography.bodyMedium, color = bd.text)
                if (auto != null && auto.kinds.isNotEmpty()) {
                    Gap(4.dp)
                    AutoSendLine(auto.copy(pcLabel = null), onKind)
                }
            }
            // 태블릿처럼 넓어도 세 버튼은 엄지가 닿는 거리에
            Row(
                Modifier.align(Alignment.CenterHorizontally).widthIn(max = 420.dp).fillMaxWidth().padding(horizontal = 40.dp, vertical = 28.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundButton("중요한 곳 표시", onMark, enabled = !rec.paused) {
                    BdIcon(R.drawable.ic_star, null, tint = if (rec.paused) bd.muted else bd.warn, size = 22.dp)
                }
                Box(
                    Modifier.size(80.dp).clip(CircleShape).background(bd.rec)
                        .clickable(onClick = onStop)
                        .semantics { contentDescription = "녹음 끝내기" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(26.dp).clip(RoundedCornerShape(5.dp)).background(Color.White))
                }
                RoundButton(if (rec.paused) "이어서 녹음" else "잠시 멈춤", onTogglePause) {
                    BdIcon(if (rec.paused) R.drawable.ic_play else R.drawable.ic_pause, null, tint = bd.text, size = 22.dp)
                }
            }
        }
    }
}

@Composable
private fun RoundButton(label: String, onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick, enabled = enabled,
        shape = CircleShape, color = bd.surface, border = BorderStroke(1.dp, bd.lineStrong),
        modifier = Modifier.size(56.dp).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/** 가운데 빨간 선 왼쪽으로 지난 소리 크기 막대, 오른쪽은 아직 녹음하지 않은 자리(작은 점) */
@Composable
private fun Waveform(levels: List<Float>, paused: Boolean, modifier: Modifier = Modifier) {
    val past = if (paused) bd.muted else bd.text2
    val future = bd.lineStrong
    val line = bd.rec
    Canvas(modifier) {
        val gap = 3.dp.toPx()
        val w = 3.dp.toPx()
        val mid = size.width / 2
        val cy = size.height / 2
        val minH = 4.dp.toPx()
        val maxH = size.height - 20.dp.toPx()
        // 지난 소리: 가운데에서 왼쪽으로, 새것이 가운데
        levels.asReversed().forEachIndexed { i, v ->
            val x = mid - (i + 1) * (w + gap)
            if (x < -w) return@forEachIndexed
            val h = (minH + (maxH - minH) * v).coerceAtLeast(minH)
            drawRoundRect(past, Offset(x, cy - h / 2), Size(w, h), CornerRadius(w / 2))
        }
        var x = mid + gap
        while (x < size.width) {
            drawRoundRect(future, Offset(x, cy - minH / 2), Size(w, minH), CornerRadius(w / 2))
            x += w + gap
        }
        drawRoundRect(line, Offset(mid - 1.dp.toPx(), 10.dp.toPx()), Size(2.dp.toPx(), size.height - 20.dp.toPx()), CornerRadius(1.dp.toPx()))
    }
}
