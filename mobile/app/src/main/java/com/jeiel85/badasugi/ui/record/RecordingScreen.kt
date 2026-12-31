package com.jeiel85.badasugi.ui.record

import android.app.Activity
import android.os.SystemClock
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.record.RecorderState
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

/** 보이는 종이띠 수 (새 소리가 오른쪽 끝) */
private const val BARS = 40

/**
 * 녹음 중 화면: 큰 시계 · 선 종이띠(소리) · 중요 표시 · 잠시 멈춤 · 끝내기.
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
    BarsOnPaper(lightPaper = rec.paused)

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

/** 빨간 종이 위에서는 상태 표시줄 글자를 희게, 노란 종이(잠시 멈춤) 위에서는 짙게 — 화면이 닫히면 되돌린다 */
@Composable
private fun BarsOnPaper(lightPaper: Boolean) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return
    DisposableEffect(window) {
        val c = WindowCompat.getInsetsController(window, view)
        val status = c.isAppearanceLightStatusBars
        val nav = c.isAppearanceLightNavigationBars
        onDispose {
            c.isAppearanceLightStatusBars = status
            c.isAppearanceLightNavigationBars = nav
        }
    }
    SideEffect {
        val c = WindowCompat.getInsetsController(window, view)
        c.isAppearanceLightStatusBars = lightPaper
        c.isAppearanceLightNavigationBars = lightPaper
    }
}

/** 녹음 중 화면의 모양 — 상태는 [RecordingScreen] 이 모아 넘긴다 (미리보기에서도 쓴다) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordingContent(
    rec: RecorderState.Recording, startedWall: Long, elapsed: Long, levels: List<Float>, after: String, auto: AutoSend?,
    onKind: (String, String) -> Unit, onMark: () -> Unit, onStop: () -> Unit, onTogglePause: () -> Unit, onCollapse: () -> Unit,
) {
    // 화면 전체가 종이 한 장: 녹음 중은 빨강, 잠시 멈추면 노랑
    val paper = if (rec.paused) bd.mark else bd.recPaper
    val ink = if (rec.paused) bd.onMark else Color.White
    val shade = Color.Black.copy(alpha = if (rec.paused) 0.08f else 0.18f)
    Surface(Modifier.fillMaxSize(), color = paper, contentColor = ink) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(R.drawable.ic_chevron_down, "목록으로 (녹음은 이어져요)", onCollapse, tint = ink)
                Spacer(Modifier.weight(1f))
                Text("${fmtTime(startedWall)} 녹음", style = MaterialTheme.typography.labelLarge, color = ink)
                HGap(20.dp)
            }
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
                Text(if (rec.paused) "잠시 멈춤" else "녹음 중", style = MaterialTheme.typography.headlineMedium, color = ink)
                Text(
                    fmtClock(elapsed),
                    // 한 시간이 넘으면 자리가 늘어나므로 조금 작게
                    style = MaterialTheme.typography.displayLarge.let { if (elapsed >= 3_600_000) it.copy(fontSize = 62.sp) else it },
                    color = ink, maxLines = 1, softWrap = false,
                    modifier = Modifier.semantics { contentDescription = "녹음 시간 ${fmtClock(elapsed)}" },
                )
            }
            Gap(20.dp)
            SoundStrips(levels, ink, Modifier.fillMaxWidth().height(150.dp))
            // 중요 표시가 많아져도 아래 '끝나면' 칸과 버튼이 밀려나지 않게 남는 칸 안에서만 넘겨 본다
            val marksScroll = rememberScrollState()
            LaunchedEffect(rec.marks.size) { marksScroll.animateScrollTo(marksScroll.maxValue) }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(marksScroll)) {
                if (rec.marks.isNotEmpty()) {
                    Gap(16.dp)
                    FlowRow(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rec.marks.forEach { m ->
                            Row(
                                Modifier.clip(RoundedCornerShape(2.dp)).background(if (rec.paused) Color.White else bd.mark)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BdIcon(R.drawable.ic_star_filled, null, tint = bd.onMark, size = 13.dp)
                                HGap(6.dp)
                                Text(fmtClock(m), style = MaterialTheme.typography.labelMedium.merge(Tabular), color = bd.onMark)
                            }
                        }
                    }
                }
            }
            Column(
                Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(10.dp)).background(shade).padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text("끝나면 $after", style = MaterialTheme.typography.bodyMedium, color = ink)
                if (auto != null && auto.kinds.isNotEmpty()) AutoSendLine(auto.copy(pcLabel = null), onKind, Modifier.offset(x = (-10).dp), color = ink)
            }
            // 태블릿처럼 넓어도 세 버튼은 엄지가 닿는 거리에
            Row(
                Modifier.align(Alignment.CenterHorizontally).widthIn(max = 420.dp).fillMaxWidth().padding(horizontal = 40.dp, vertical = 28.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundButton("중요한 곳 표시", onMark, shade, enabled = !rec.paused) {
                    BdIcon(R.drawable.ic_star_filled, null, tint = if (rec.paused) ink.copy(alpha = 0.4f) else bd.mark, size = 24.dp)
                }
                Box(
                    Modifier.size(80.dp).clip(CircleShape).background(if (rec.paused) bd.onMark else Color.White)
                        .clickable(onClick = onStop)
                        .semantics { contentDescription = "녹음 끝내기" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(28.dp).clip(RoundedCornerShape(3.dp)).background(paper))
                }
                RoundButton(if (rec.paused) "이어서 녹음" else "잠시 멈춤", onTogglePause, shade) {
                    BdIcon(if (rec.paused) R.drawable.ic_play else R.drawable.ic_pause, null, tint = ink, size = 24.dp)
                }
            }
        }
    }
}

@Composable
private fun RoundButton(label: String, onClick: () -> Unit, color: Color, enabled: Boolean = true, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick, enabled = enabled,
        shape = CircleShape, color = color,
        modifier = Modifier.size(60.dp).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/** 선 종이띠로 보는 소리 크기 — 새 소리가 오른쪽 끝에 서고 왼쪽으로 밀려난다. 아직 소리가 없는 자리는 낮은 띠 */
@Composable
private fun SoundStrips(levels: List<Float>, ink: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val slot = size.width / BARS
        val w = slot * 0.62f
        val low = 5.dp.toPx()
        val base = size.height - 2.dp.toPx()
        for (i in 0 until BARS) {
            val v = levels.getOrNull(levels.size - BARS + i)
            val h = if (v == null) low else (low + (base - low) * v).coerceAtLeast(low)
            drawRect(ink, Offset(i * slot + (slot - w) / 2, base - h), Size(w, h), alpha = if (v == null) 0.4f else 1f)
        }
        drawRect(ink, Offset(0f, base), Size(size.width, 2.dp.toPx()))
    }
}
