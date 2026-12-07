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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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

    val rec = r
    LaunchedEffect(rec?.state) {
        while (rec?.state == RecordingState.SENT_TO_PC) {
            vm.syncNow()
            delay(5_000)
        }
    }

    // 아래 탭을 덮고 터치도 막는다
    Surface(Modifier.fillMaxSize(), color = bd.bg) { Column(Modifier.fillMaxSize()) {
        TopBar("", onBack = onBack) {
            val text = t?.let { tr -> textFor(rec, tr) }
            IconAction(R.drawable.ic_copy, "복사", { text?.let { copy(context, it) } }, enabled = text != null)
            IconAction(R.drawable.ic_share, "공유", { text?.let { share(context, rec?.title ?: "받아쓰기", it) } }, enabled = text != null)
            IconAction(R.drawable.ic_trash, "지우기", { confirmDelete = true })
        }
        if (rec == null) {
            Text("지운 녹음이에요", color = bd.muted, modifier = Modifier.padding(24.dp))
            return@Column
        }
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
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
                Player(vm.audioFile)
                Gap(12.dp)
                if (rec.state != RecordingState.DONE || rec.message != null) {
                    StatusCard(rec, linked = links.isNotEmpty(), onPhone = vm::transcribe, onPc = { sending = true }, onCancel = vm::cancel)
                    Gap(16.dp)
                }
            }
            val tr = t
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
                        LineRow(line, showSpeaker = line.speaker != null && line.speaker != tr.lines.getOrNull(i - 1)?.speaker)
                    }
                    if (summary != null) tr.engine?.let { e ->
                        item { Gap(8.dp); Text(e, style = MaterialTheme.typography.bodySmall, color = bd.muted) }
                    }
                }
            }
            if (rec.state == RecordingState.DONE && rec.message == null) {
                item {
                    Gap(24.dp)
                    HorizontalDivider(color = bd.line)
                    Gap(8.dp)
                    Text("다시 받아 적기", style = MaterialTheme.typography.bodySmall, color = bd.muted, modifier = Modifier.padding(start = 4.dp))
                    Row {
                        QuietButton("휴대폰에서", vm::transcribe)
                        if (links.isNotEmpty()) QuietButton("PC로 보내기", { sending = true })
                    }
                }
            }
        }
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
            Text("PC 로 보내려면 PC 탭에서 먼저 연결해요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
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
internal fun LineRow(l: TranscriptLine, showSpeaker: Boolean) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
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
            Text(fmtClock(l.startMs), style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted, modifier = Modifier.width(52.dp).padding(top = 4.dp))
            SelectionContainer(Modifier.weight(1f)) { Text(l.text, style = MaterialTheme.typography.bodyLarge, color = bd.text) }
        }
    }
    HorizontalDivider(color = bd.line)
}

@Composable
private fun Player(file: java.io.File) {
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableStateOf(0) }
    var dur by remember { mutableStateOf(0) }
    DisposableEffect(file) {
        onDispose {
            player?.release()
            player = null
        }
    }
    LaunchedEffect(playing) {
        while (playing) {
            player?.let { pos = it.currentPosition }
            delay(200)
        }
    }
    fun ensure(): MediaPlayer? = player ?: runCatching {
        MediaPlayer().apply {
            setDataSource(file.absolutePath)
            prepare()
            setOnCompletionListener { playing = false; pos = 0; seekTo(0) }
        }
    }.getOrNull()?.also { player = it; dur = it.duration }

    BdCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (playing) "멈춤" else "재생", {
                val p = ensure() ?: return@IconAction
                if (playing) { p.pause(); playing = false } else { p.start(); playing = true }
            }, enabled = file.isFile, tint = bd.text)
            Slider(
                value = if (dur > 0) pos.toFloat() / dur else 0f,
                onValueChange = { f -> ensure()?.let { p -> pos = (f * p.duration).toInt(); p.seekTo(pos) } },
                modifier = Modifier.weight(1f),
                enabled = file.isFile,
                colors = SliderDefaults.colors(thumbColor = bd.accent, activeTrackColor = bd.accent, inactiveTrackColor = bd.sunken),
            )
            HGap(8.dp)
            Text(fmtClock(pos.toLong()), style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted)
        }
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

