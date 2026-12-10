package com.jeiel85.badasugi.ui.detail

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.data.Transcript
import com.jeiel85.badasugi.data.TranscriptLine
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.HGap
import com.jeiel85.badasugi.ui.IconAction
import com.jeiel85.badasugi.ui.NoteBox
import com.jeiel85.badasugi.ui.ProgressLine
import com.jeiel85.badasugi.ui.QuietButton
import com.jeiel85.badasugi.ui.SecondaryButton
import com.jeiel85.badasugi.ui.SectionLabel
import com.jeiel85.badasugi.ui.SpeakerDot
import com.jeiel85.badasugi.ui.StateText
import com.jeiel85.badasugi.ui.Tabular
import com.jeiel85.badasugi.ui.TopBar
import com.jeiel85.badasugi.ui.SummaryView
import com.jeiel85.badasugi.ui.aiTitle
import com.jeiel85.badasugi.ui.send.SendToPcSheet
import com.jeiel85.badasugi.ui.fmtClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import com.jeiel85.badasugi.ui.BdIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import com.jeiel85.badasugi.ui.fmtDate
import com.jeiel85.badasugi.ui.fmtDuration
import com.jeiel85.badasugi.ui.theme.bd
import com.jeiel85.badasugi.ui.theme.speakerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailViewModel(private val c: AppContainer, private val id: String) : ViewModel() {
    val recording = c.recordings.all.map { l -> l.firstOrNull { it.id == id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.recordings.get(id))
    val transcript = MutableStateFlow<Transcript?>(null)
    val pcLinks = c.pc.links
    fun pcName(pcId: String?): String? = c.pc.get(pcId)?.label

    init {
        // 다 되면(또는 처음 열 때) 받아 적은 글을 읽는다
        viewModelScope.launch {
            recording.collect { r ->
                if (r != null && (r.state == RecordingState.DONE || transcript.value == null)) {
                    transcript.value = withContext(Dispatchers.IO) { c.recordings.transcript(id) }
                }
            }
        }
    }

    val audioFile get() = c.recordings.audio(id)

    fun transcribe() = c.jobs.transcribe(id)

    fun cancel() = c.jobs.cancelFor(id)
    fun syncNow() = viewModelScope.launch { c.pcSync.syncOnce() }

    fun delete() {
        c.jobs.cancelFor(id)
        c.recordings.delete(id)
    }
}

@Composable
fun DetailScreen(c: AppContainer, id: String, onBack: () -> Unit) {
    val vm: DetailViewModel = viewModel(key = "detail-$id") { DetailViewModel(c, id) }
    val r by vm.recording.collectAsState()
    val t by vm.transcript.collectAsState()
    val links by vm.pcLinks.collectAsState()
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    var sending by rememberSaveable { mutableStateOf(false) }
    var showText by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val player = rememberPlayer(vm.audioFile)

    val rec = r
    LaunchedEffect(rec?.state) {
        while (rec?.state == RecordingState.SENT_TO_PC) {
            vm.syncNow()
            delay(5_000)
        }
    }

    // 처음 화면을 덮고 터치도 막는다
    Surface(Modifier.fillMaxSize(), color = bd.bg) { Column(Modifier.fillMaxSize()) {
        val text = t?.let { tr -> textFor(rec, tr) }
        TopBar("", onBack = onBack) {
            IconAction(R.drawable.ic_share, "공유", { text?.let { share(context, rec?.title ?: "받아쓰기", it) } }, enabled = text != null)
            if (rec != null) Box {
                IconAction(R.drawable.ic_more, "더 보기", { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.background(bd.elev)) {
                    MenuItem("받아 적은 글 복사", enabled = text != null) { menu = false; text?.let { copy(context, it) } }
                    if (!rec.busy) {
                        if (links.isNotEmpty()) MenuItem(if (rec.uploadId != null) "PC 로 다시 보내기" else "PC 로 보내기") { menu = false; sending = true }
                        MenuItem(if (rec.state == RecordingState.DONE) "휴대폰에서 다시 받아 적기" else "휴대폰에서 받아 적기") { menu = false; vm.transcribe() }
                    }
                    HorizontalDivider(color = bd.line)
                    MenuItem("지우기", danger = true) { menu = false; confirmDelete = true }
                }
            }
        }
        if (rec == null) {
            Text("지운 녹음이에요", color = bd.muted, modifier = Modifier.padding(24.dp))
            return@Column
        }
        val tr = t
        // 재생 위치에 해당하는 줄 — 한 번이라도 재생했을 때만 칠한다
        val current = if (tr != null && player.started) tr.lines.indexOfLast { it.startMs <= player.pos } else -1
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        ) {
            item {
                // 제목은 머리줄이 아니라 여기서 — AI 가 붙인 긴 제목도 잘리지 않게
                Text(aiTitle(rec.title) ?: rec.title, style = MaterialTheme.typography.titleLarge, color = bd.text)
                Gap(4.dp)
                val meta = listOfNotNull(
                    fmtDate(rec.createdAt), fmtDuration(rec.durationMs), rec.templateName,
                    vm.pcName(rec.pcId)?.takeIf { rec.uploadId != null }?.let { "$it 에서" },
                ).joinToString(" · ")
                Text(meta, style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted)
                Gap(14.dp)
                if (rec.state != RecordingState.DONE || rec.message != null) {
                    StatusCard(rec, linked = links.isNotEmpty(), onPhone = vm::transcribe, onPc = { sending = true }, onCancel = vm::cancel)
                    Gap(16.dp)
                }
            }
            if (tr != null) {
                val summary = tr.summary?.takeIf { it.isNotBlank() }
                if (summary != null) {
                    item {
                        Tabs(listOf("요약", "받아 적은 글 ${tr.lines.size}"), if (showText) 1 else 0) { showText = it == 1 }
                        Gap(14.dp)
                    }
                }
                if (summary != null && !showText) {
                    item { SummaryView(summary) }
                } else {
                    item {
                        if (summary == null) SectionLabel("받아 적은 글" + (tr.engine?.let { " · $it" } ?: ""))
                        if (tr.lines.isEmpty()) Text("말소리를 찾지 못했어요", color = bd.muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    itemsIndexed(tr.lines) { i, line ->
                        LineRow(
                            line, showSpeaker = line.speaker != null && line.speaker != tr.lines.getOrNull(i - 1)?.speaker,
                            active = i == current,
                            onClick = if (player.available) ({ player.seek(line.startMs, play = true) }) else null,
                        )
                    }
                    if (summary != null) tr.engine?.let { e ->
                        item { Gap(8.dp); Text(e, style = MaterialTheme.typography.bodySmall, color = bd.muted) }
                    }
                }
            }
        }
        PlayerBar(player, rec.marks, rec.durationMs)
    } }

    if (sending) SendToPcSheet(c, id, onDismiss = { sending = false })
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("이 녹음을 지울까요?") },
            text = { Text("녹음 파일과 받아 적은 글이 이 휴대폰에서 지워져요. PC 로 보낸 기록은 PC 에 남아요.") },
            confirmButton = {
                QuietButton("지우기", {
                    confirmDelete = false
                    vm.delete()
                    onBack()
                }, danger = true)
            },
            dismissButton = { QuietButton("그만두기", { confirmDelete = false }) },
            containerColor = bd.elev,
        )
    }
}

@Composable
private fun MenuItem(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, color = when { !enabled -> bd.muted; danger -> bd.rec; else -> bd.text }) },
        onClick = onClick, enabled = enabled,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusCard(r: Recording, linked: Boolean, onPhone: () -> Unit, onPc: () -> Unit, onCancel: () -> Unit) {
    BdCard(Modifier.fillMaxWidth()) {
        StateText(r)
        if (r.busy) {
            Gap(8.dp)
            ProgressLine(if (r.state == RecordingState.SENT_TO_PC && r.progress == 0) null else r.progress)
        }
        r.message?.let {
            Gap(6.dp)
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (r.state == RecordingState.FAILED) bd.rec else bd.text2)
        }
        Gap(12.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (r.state) {
                RecordingState.TRANSCRIBING, RecordingState.SENDING -> SecondaryButton("멈추기", onCancel)
                RecordingState.SENT_TO_PC -> Text("PC 가 받아 적으면 여기로 가져와요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
                else -> {
                    SecondaryButton(if (r.state == RecordingState.DONE) "휴대폰에서 다시 받아 적기" else "휴대폰에서 받아 적기", onPhone)
                    SecondaryButton("PC로 보내기", onPc, enabled = linked)
                }
            }
        }
        if (!linked && !r.busy) {
            Gap(6.dp)
            Text("PC 로 보내려면 설정 → PC 연결에서 먼저 연결해요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
        }
    }
}

/** 밑줄 탭 (요약 · 받아 적은 글) — 포인트색 밑줄 하나, 나머지는 회색 */
@Composable
internal fun Tabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            labels.forEachIndexed { i, label ->
                Column(Modifier.width(IntrinsicSize.Max).clickable { onSelect(i) }) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge.merge(Tabular),
                        color = if (i == selected) bd.text else bd.muted,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (i == selected) bd.accent else Color.Transparent))
                }
            }
        }
        HorizontalDivider(color = bd.line)
    }
}

@Composable
internal fun LineRow(l: TranscriptLine, showSpeaker: Boolean, active: Boolean = false, onClick: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (active) bd.accentSoft else Color.Transparent)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "여기부터 듣기", onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        if (showSpeaker) {
            Gap(6.dp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                SpeakerDot(speakerColor(l.speakerNo))
                HGap(6.dp)
                Text(l.speaker.orEmpty(), style = MaterialTheme.typography.labelLarge, color = bd.text)
            }
            Gap(2.dp)
        }
        Row {
            Text(fmtClock(l.startMs), style = MaterialTheme.typography.bodySmall.merge(Tabular), color = if (active) bd.accent else bd.muted, modifier = Modifier.width(52.dp).padding(top = 4.dp))
            // 줄을 누르면 그 시각부터 듣는다 — 글은 길게 눌러 골라 복사할 수 있다
            SelectionContainer(Modifier.weight(1f)) { Text(l.text, style = MaterialTheme.typography.bodyLarge, color = bd.text) }
        }
    }
    HorizontalDivider(color = bd.line)
}

/** 녹음 재생 — 화면이 사라지면 놓는다. 속도는 재생할 때 맞춘다(멈춘 채 바꾸면 기기에 따라 재생이 시작돼서) */
@Stable
internal class PlayerState(private val file: java.io.File) {
    private var player: MediaPlayer? = null
    var playing by mutableStateOf(false); private set
    var pos by mutableLongStateOf(0L); private set
    var dur by mutableLongStateOf(0L); private set
    var speed by mutableFloatStateOf(1f); private set
    /** 한 번이라도 재생하거나 옮겼는지 — 그 전에는 지금 줄을 칠하지 않는다 */
    var started by mutableStateOf(false); private set
    val available: Boolean get() = file.isFile

    private fun ensure(): MediaPlayer? = player ?: runCatching {
        MediaPlayer().apply {
            setDataSource(file.absolutePath)
            prepare()
            setOnCompletionListener { this@PlayerState.playing = false; this@PlayerState.pos = 0; seekTo(0) }
        }
    }.getOrNull()?.also { player = it; dur = it.duration.toLong() }

    fun toggle() {
        val p = ensure() ?: return
        if (playing) { p.pause(); playing = false } else start(p)
    }

    private fun start(p: MediaPlayer) {
        p.start()
        // 멈춘 동안 속도를 바꿨을 수 있으니 1.0× 이어도 매번 맞춘다
        runCatching { p.playbackParams = p.playbackParams.setSpeed(speed) }
        playing = true
        started = true
    }

    fun seek(ms: Long, play: Boolean = false) {
        val p = ensure() ?: return
        pos = ms.coerceIn(0, dur.coerceAtLeast(0))
        p.seekTo(pos.toInt())
        started = true
        if (play && !playing) start(p)
    }

    fun skip(deltaMs: Long) = seek(pos + deltaMs)

    fun nextSpeed() {
        speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]
        val p = player ?: return
        if (playing) runCatching { p.playbackParams = p.playbackParams.setSpeed(speed) }
    }

    fun tick() { player?.takeIf { playing }?.let { pos = it.currentPosition.toLong() } }

    fun release() {
        player?.release()
        player = null
        playing = false
    }

    companion object {
        val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)
    }
}

@Composable
internal fun rememberPlayer(file: java.io.File): PlayerState {
    val state = remember(file) { PlayerState(file) }
    DisposableEffect(state) { onDispose { state.release() } }
    LaunchedEffect(state.playing) {
        while (state.playing) {
            state.tick()
            delay(200)
        }
    }
    return state
}

/** 아래에 붙은 재생 막대: 위치(중요 표시는 노란 눈금) · 10초 뒤로 · 재생 · 10초 앞으로 · 속도 */
@Composable
internal fun PlayerBar(p: PlayerState, marks: List<Long>, fallbackDur: Long) {
    val dur = if (p.dur > 0) p.dur else fallbackDur
    Surface(color = bd.surface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(color = bd.lineStrong)
            SeekBar(
                fraction = if (dur > 0) p.pos.toFloat() / dur else 0f,
                marks = if (dur > 0) marks.map { it.toFloat() / dur } else emptyList(),
                enabled = p.available,
                onSeek = { f -> p.seek((f * dur).toLong()) },
                step = if (dur > 0) (10_000f / dur).coerceAtMost(1f) else 0.1f,
                position = "${fmtClock(p.pos)} / ${fmtClock(dur)}",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${fmtClock(p.pos)} / ${fmtClock(dur)}",
                    style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted,
                    modifier = Modifier.weight(1f),
                )
                TextAction("−10", "10초 뒤로", enabled = p.available) { p.skip(-10_000) }
                HGap(4.dp)
                Box(
                    Modifier.size(52.dp).clip(CircleShape).background(if (p.available) bd.text else bd.muted)
                        .clickable(enabled = p.available) { p.toggle() }
                        .semantics { contentDescription = if (p.playing) "멈춤" else "재생" },
                    contentAlignment = Alignment.Center,
                ) {
                    BdIcon(if (p.playing) R.drawable.ic_pause else R.drawable.ic_play, null, tint = bd.bg, size = 22.dp)
                }
                HGap(4.dp)
                TextAction("+10", "10초 앞으로", enabled = p.available) { p.skip(10_000) }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    Surface(
                        onClick = { p.nextSpeed() }, enabled = p.available,
                        shape = RoundedCornerShape(999.dp), color = bd.surface, border = BorderStroke(1.dp, bd.lineStrong),
                        modifier = Modifier.semantics { contentDescription = "재생 속도 ${speedLabel(p.speed)}" },
                    ) {
                        Text(speedLabel(p.speed), style = MaterialTheme.typography.labelMedium.merge(Tabular), color = bd.text,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                }
            }
        }
    }
}

internal fun speedLabel(s: Float): String = (if (s == s.toInt().toFloat()) "%.1f" else "%s").format(s) + "×"

@Composable
private fun TextAction(text: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge.merge(Tabular), color = if (enabled) bd.text2 else bd.muted)
    }
}

/** Page Up · Down 한 번에 ← → 몇 번만큼 옮기는지 */
private const val PAGE_STEPS = 6

/**
 * 눌러 옮기고 끌어 찾는 막대 — 중요 표시 자리에 눈금.
 * TalkBack 은 진행 정도와 '위치 옮기기'(setProgress)로, 키보드는 ← → 로 [step] 만큼,
 * Page Up · Down 으로 [PAGE_STEPS] 배, Home · End 로 처음 · 끝으로 옮긴다
 */
@Composable
private fun SeekBar(
    fraction: Float, marks: List<Float>, enabled: Boolean, onSeek: (Float) -> Unit,
    step: Float, position: String, modifier: Modifier = Modifier,
) {
    val track = bd.lineStrong
    val fill = bd.accent
    val mark = bd.warn
    val now = fraction.coerceIn(0f, 1f)
    Canvas(
        modifier.height(28.dp)
            .semantics {
                contentDescription = "재생 위치"
                stateDescription = position
                progressBarRangeInfo = ProgressBarRangeInfo(now, 0f..1f)
                if (enabled) setProgress { v -> onSeek(v.coerceIn(0f, 1f)); true } else disabled()
            }
            .onKeyEvent { e ->
                if (!enabled || e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> { onSeek((now - step).coerceIn(0f, 1f)); true }
                    Key.DirectionRight -> { onSeek((now + step).coerceIn(0f, 1f)); true }
                    // Page Up · Down 은 ← → 의 여섯 배(10초씩이면 1분) — 긴 회의에서 빨리 넘기게
                    Key.PageUp -> { onSeek((now - step * PAGE_STEPS).coerceIn(0f, 1f)); true }
                    Key.PageDown -> { onSeek((now + step * PAGE_STEPS).coerceIn(0f, 1f)); true }
                    Key.MoveHome -> { onSeek(0f); true }
                    Key.MoveEnd -> { onSeek(1f); true }
                    else -> false
                }
            }
            .focusable(enabled)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { o -> onSeek((o.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures { change, _ -> onSeek((change.position.x / size.width).coerceIn(0f, 1f)) }
            },
    ) {
        val cy = size.height / 2
        val h = 4.dp.toPx()
        val f = fraction.coerceIn(0f, 1f)
        drawRoundRect(track, Offset(0f, cy - h / 2), Size(size.width, h), CornerRadius(h / 2))
        drawRoundRect(fill, Offset(0f, cy - h / 2), Size(size.width * f, h), CornerRadius(h / 2))
        marks.forEach { m ->
            val x = size.width * m.coerceIn(0f, 1f)
            drawRoundRect(mark, Offset(x - 1.5.dp.toPx(), cy - 5.dp.toPx()), Size(3.dp.toPx(), 10.dp.toPx()), CornerRadius(1.dp.toPx()))
        }
        drawCircle(fill, 7.dp.toPx(), Offset(size.width * f, cy))
    }
}

private fun textFor(r: Recording?, t: Transcript): String = buildString {
    r?.let { appendLine(it.title); appendLine() }
    t.summary?.takeIf { it.isNotBlank() }?.let { appendLine("[요약]"); appendLine(it); appendLine() }
    append(t.plainText)
}

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText("받아쓰기", text))
    Toast.makeText(context, "복사했어요", Toast.LENGTH_SHORT).show()
}

private fun share(context: Context, title: String, text: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(i, "받아 적은 글 보내기"))
}

