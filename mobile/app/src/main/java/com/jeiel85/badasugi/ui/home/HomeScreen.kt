package com.jeiel85.badasugi.ui.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.link.KindRoutes
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.link.PcSessionSummary
import com.jeiel85.badasugi.link.PcTemplate
import com.jeiel85.badasugi.record.RecorderState
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.BdIcon
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.HGap
import com.jeiel85.badasugi.ui.IconAction
import com.jeiel85.badasugi.ui.ProgressLine
import com.jeiel85.badasugi.ui.QuietButton
import com.jeiel85.badasugi.ui.RecordButton
import com.jeiel85.badasugi.ui.SectionLabel
import com.jeiel85.badasugi.ui.StateText
import com.jeiel85.badasugi.ui.Tabular
import com.jeiel85.badasugi.ui.TopBar
import com.jeiel85.badasugi.ui.aiTitle
import com.jeiel85.badasugi.ui.dayLabel
import com.jeiel85.badasugi.ui.fmtClock
import com.jeiel85.badasugi.ui.fmtDuration
import com.jeiel85.badasugi.ui.fmtTime
import com.jeiel85.badasugi.ui.send.SendToPcSheet
import com.jeiel85.badasugi.ui.theme.bd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** 목록에 쓸 받아 적은 글: 미리보기 한 줄 · 찾기용 글(소문자) */
internal data class RowText(val preview: String?, val search: String)

/** 연결한 PC 의 회의 기록 하나 — 어느 PC 의 것인지와 함께 */
data class PcRecord(val pcId: String, val pcLabel: String, val s: PcSessionSummary)

/** 처음 화면 목록 거르기: 전체 · 이 휴대폰 · PC 하나(그 PC 로 보낸 것) · PC 기록 */
internal object Filter {
    const val ALL = "all"
    const val PHONE = "phone"
    const val PC_RECORDS = "pcs"
    fun pc(pcId: String) = "pc:$pcId"
}

/** PC 로 보냈거나 보내는 중인 녹음이면 그 PC — v0.5 에 보낸 것(pcId 없음)은 먼저 고를 PC */
internal fun sentTo(r: Recording, preferred: String?): String? =
    if (r.uploadId != null || r.state == RecordingState.SENDING || r.state == RecordingState.SENT_TO_PC) r.pcId ?: preferred else null

internal fun matches(r: Recording, filter: String, preferred: String?): Boolean = when {
    filter == Filter.PHONE -> sentTo(r, preferred) == null
    filter.startsWith("pc:") -> sentTo(r, preferred) == filter.removePrefix("pc:")
    else -> true
}

/** 찾는 말이 제목 · 녹음 종류 · 받아 적은 글 · 요약 어디에든 있으면 */
internal fun matchesQuery(r: Recording, text: RowText?, query: String): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return true
    return r.title.lowercase().contains(q) || r.templateName?.lowercase()?.contains(q) == true || text?.search?.contains(q) == true
}

/**
 * 목록 미리보기 한 줄: 요약이 있으면 요약의 첫 내용 줄(제목 · 글머리표 · [12:04] 시각은 뺀다), 없으면 받아 적은 첫 줄
 */
internal fun previewOf(summary: String?, firstLines: List<String>): String? {
    summary?.lineSequence()?.map { it.trim() }
        ?.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("---") }
        ?.map { line ->
            line.replace(Regex("^([-*+]|\\d+\\.)\\s+"), "")
                .replace(Regex("^\\[[ xX]]\\s+"), "")
                .replace(Regex("\\s*\\[\\d{1,2}:\\d{2}(:\\d{2})?]"), "")
                .replace("**", "")
                .trim()
        }
        ?.firstOrNull { it.isNotEmpty() }
        ?.let { return it }
    return firstLines.map { it.trim() }.firstOrNull { it.isNotEmpty() }
}

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    val recordings = c.recordings.all
    val recorder = c.recorder.state
    val recorderError = c.recorder.error
    val ask = c.askAfterRecord
    val pcLinks = c.pc.links
    val settings = c.settings.flow
    val kinds = c.pc.kinds
    val routes = c.pc.routes
    val defaultPc = c.pc.defaultId

    /** 녹음 id → 받아 적은 글(미리보기 · 찾기용). 다 된 녹음만, 받아 적은 글 파일이 바뀌면 다시 읽는다 */
    internal val texts = MutableStateFlow<Map<String, RowText>>(emptyMap())
    private val textKeys = HashMap<String, String>()

    val pcRecords = MutableStateFlow<List<PcRecord>>(emptyList())
    val pcRecordsError = MutableStateFlow<String?>(null)
    val loadingPc = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            recordings.collect { list -> loadTexts(list) }
        }
    }

    private suspend fun loadTexts(list: List<Recording>) {
        val ids = list.map { it.id }.toSet()
        texts.update { m -> m.filterKeys { it in ids } }
        textKeys.keys.retainAll(ids)
        for (r in list) {
            if (r.state != RecordingState.DONE) { textKeys.remove(r.id); continue }
            // 다시 받아 적어도 상태 · 메시지 · 보낸 번호는 같을 수 있어 파일을 고친 시각까지 본다
            val stamp = withContext(Dispatchers.IO) { c.recordings.transcriptStamp(r.id) }
            val key = "${r.message}|${r.uploadId}|$stamp"
            if (textKeys[r.id] == key) continue
            textKeys[r.id] = key
            val t = withContext(Dispatchers.IO) { c.recordings.transcript(r.id) } ?: continue
            val text = RowText(
                preview = previewOf(t.summary, t.lines.take(3).map { it.text }),
                search = ((t.summary ?: "") + "\n" + t.plainText).lowercase(),
            )
            texts.update { it + (r.id to text) }
        }
    }

    fun chooseKind(id: String, name: String) = c.chooseKind(id, name)
    fun refreshKinds() = viewModelScope.launch { c.refreshKinds() }

    fun start(context: Context) = c.recorder.start(context)
    fun stop(context: Context) = c.recorder.stop(context)
    fun clearError() { c.recorder.error.value = null }

    fun transcribe(id: String) { c.askAfterRecord.value = null; c.jobs.transcribe(id) }

    fun later() { c.askAfterRecord.value = null }

    fun phoneProblem() = c.phoneProblem()

    /** '다음부터 묻지 않고 이대로 해요' */
    fun remember(mode: AfterRecord) = c.settings.update { it.copy(afterRecord = mode) }

    /** 화면이 보이는 동안 PC 쪽 진행을 자주 가져온다 */
    fun syncNow() = viewModelScope.launch { c.pcSync.syncOnce() }

    /** 연결한 모든 PC 의 회의 기록을 모아 새것부터 — 닿지 않는 PC 는 건너뛰고 알린다 */
    fun loadPcRecords() {
        if (loadingPc.value) return
        val links = c.pc.links.value
        if (links.isEmpty()) { pcRecords.value = emptyList(); return }
        loadingPc.value = true
        viewModelScope.launch {
            val results = links.map { l ->
                async {
                    try {
                        Result.success(c.clientFor(l).sessions(50).map { PcRecord(l.pcId, l.label, it) })
                    } catch (e: IOException) {
                        Result.failure<List<PcRecord>>(IOException("${l.label}: ${e.message ?: "PC 에 닿지 않아요"}", e))
                    }
                }
            }.awaitAll()
            pcRecords.value = results.flatMap { it.getOrDefault(emptyList()) }.sortedByDescending { it.s.startedAt }
            pcRecordsError.value = results.mapNotNull { it.exceptionOrNull()?.message }.joinToString("\n").ifEmpty { null }
            loadingPc.value = false
        }
    }
}

@Composable
fun HomeScreen(
    c: AppContainer,
    onOpen: (String) -> Unit,
    onOpenPcRecord: (pcId: String, sessionId: String) -> Unit,
    onSettings: () -> Unit,
    onExpandRecording: () -> Unit,
) {
    val vm: HomeViewModel = viewModel { HomeViewModel(c) }
    val context = LocalContext.current
    val list by vm.recordings.collectAsState()
    val rec by vm.recorder.collectAsState()
    val ask by vm.ask.collectAsState()
    val links by vm.pcLinks.collectAsState()
    val error by vm.recorderError.collectAsState()
    val texts by vm.texts.collectAsState()
    val pcRecords by vm.pcRecords.collectAsState()
    val pcError by vm.pcRecordsError.collectAsState()
    val loadingPc by vm.loadingPc.collectAsState()
    var sendId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    val settings by vm.settings.collectAsState()
    val kinds by vm.kinds.collectAsState()
    val routes by vm.routes.collectAsState()
    val defaultPc by vm.defaultPc.collectAsState()
    val preferred = (links.firstOrNull { it.pcId == defaultPc } ?: links.firstOrNull())?.pcId
    val autoSend = autoSendFor(settings.afterRecord, links, kinds, settings.lastTemplate, settings.lastTemplateName, routes, defaultPc)
    LaunchedEffect(autoSend != null, links.map { it.pcId }) { if (autoSend != null) vm.refreshKinds() }

    // 끊은 PC 의 거르기를 보고 있었으면 전체로
    LaunchedEffect(links.map { it.pcId }) {
        if (filter.startsWith("pc:") && links.none { Filter.pc(it.pcId) == filter }) filter = Filter.ALL
        if (filter == Filter.PC_RECORDS && links.isEmpty()) filter = Filter.ALL
    }
    LaunchedEffect(filter) { if (filter == Filter.PC_RECORDS) vm.loadPcRecords() }

    val permissions = remember {
        buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) vm.start(context)
        else vm.recorderError.value = "녹음하려면 마이크 권한이 필요해요"
    }
    fun onRecordClick() {
        if (rec is RecorderState.Recording) {
            onExpandRecording()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            vm.start(context)
        } else {
            launcher.launch(permissions)
        }
    }

    // PC 에서 받아 적는 중인 것이 있으면 5초마다
    val waitingPc = list.any { it.state == RecordingState.SENT_TO_PC }
    LaunchedEffect(waitingPc) {
        while (waitingPc) {
            vm.syncNow()
            delay(5_000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("받아쓰기") {
            PcChip(links, preferred, onSettings)
            IconAction(R.drawable.ic_sliders, "설정", onSettings, tint = bd.text2)
        }
        SearchField(query, { query = it }, Modifier.padding(horizontal = 16.dp))
        Gap(10.dp)
        FilterChips(links, filter) { filter = it }
        Gap(4.dp)
        Box(Modifier.weight(1f)) {
            if (filter == Filter.PC_RECORDS) {
                PcRecordList(pcRecords, query, loadingPc, pcError, onRefresh = vm::loadPcRecords, onOpen = onOpenPcRecord)
            } else {
                val shown = list.filter { matches(it, filter, preferred) && matchesQuery(it, texts[it.id], query) }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (shown.isEmpty()) {
                        item {
                            Gap(6.dp)
                            Text(
                                when {
                                    query.isNotBlank() -> "'${query.trim()}' 이(가) 들어간 녹음이 없어요"
                                    list.isEmpty() -> "아직 녹음이 없어요. 아래 버튼을 눌러 회의 · 대화 · 모임을 녹음해 보세요."
                                    else -> "여기에 해당하는 녹음이 없어요"
                                },
                                style = MaterialTheme.typography.bodyMedium, color = bd.muted,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                            )
                        }
                    }
                    // 날짜별로 묶는다 — 줄에는 시각만
                    shown.groupBy { dayLabel(it.createdAt) }.forEach { (day, rs) ->
                        item(key = "day-$day") {
                            Gap(6.dp)
                            SectionLabel(day)
                        }
                        items(rs, key = { it.id }) { r ->
                            RecordingRow(
                                r,
                                preview = texts[r.id]?.preview,
                                pcLabel = sentTo(r, preferred)?.let { id -> links.firstOrNull { it.pcId == id }?.label },
                                onRetry = if (r.state == RecordingState.FAILED) {
                                    { if (links.isNotEmpty()) sendId = r.id else vm.transcribe(r.id) }
                                } else null,
                                retryLabel = if (links.isNotEmpty()) "다시 보내기" else "휴대폰에서 받아 적기",
                            ) { onOpen(r.id) }
                        }
                    }
                }
            }
        }
        RecordDock(rec, ::onRecordClick, autoSend, vm::chooseKind, onExpand = onExpandRecording)
    }

    ask?.let { id ->
        list.firstOrNull { it.id == id }?.let { r ->
            AfterRecordSheet(
                r, linked = links.isNotEmpty(), phoneProblem = remember(id, settings) { vm.phoneProblem() },
                onPc = { always -> if (always) vm.remember(AfterRecord.PC); vm.later(); sendId = id },
                onPhone = { always -> if (always) vm.remember(AfterRecord.PHONE); vm.transcribe(id) },
                onSetup = { vm.later(); onSettings() },
                onLater = { vm.later() },
            )
        } ?: vm.later()
    }
    sendId?.let { id -> SendToPcSheet(c, id, onDismiss = { sendId = null }) }
    error?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.clearError() },
            text = { Text(msg) },
            confirmButton = { QuietButton("확인", { vm.clearError() }) },
            containerColor = bd.elev,
        )
    }
}

/** 녹음이 끝나면 PC 로 저절로 보낼 때만: 녹음 종류를 고르고, 그 종류에 정해 둔 PC 를 보인다 */
internal fun autoSendFor(
    mode: AfterRecord, links: List<PcLink>, kinds: List<PcTemplate>, kindId: String?, kindName: String?,
    routes: Map<String, String>, defaultPc: String?,
): AutoSend? {
    if (mode != AfterRecord.PC || links.isEmpty()) return null
    val fallback = (links.firstOrNull { it.pcId == defaultPc } ?: links.first()).pcId
    val pc = KindRoutes.pcFor(kindId, routes, links.map { it.pcId }, fallback)
    return AutoSend(kinds, kindId, kindName, links.firstOrNull { it.pcId == pc }?.label)
}

/** PC 로 저절로 보낼 때 녹음 화면에 보이는 것: 고를 종류들 · 고른 종류 · 보낼 PC */
internal data class AutoSend(val kinds: List<PcTemplate>, val kindId: String?, val kindName: String?, val pcLabel: String?)

/** 머리의 PC 표시 — 누르면 설정의 PC 연결로 */
@Composable
private fun PcChip(links: List<PcLink>, preferred: String?, onClick: () -> Unit) {
    val text = when {
        links.isEmpty() -> "PC 연결하기"
        links.size == 1 -> links[0].label
        else -> "${links.firstOrNull { it.pcId == preferred }?.label ?: links[0].label} 외 ${links.size - 1}대"
    }
    Row(
        Modifier
            .padding(end = 2.dp)
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bd.surface)
            .clickable(onClick = onClick)
            .semantics { contentDescription = "$text — PC 연결 설정" }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BdIcon(R.drawable.ic_monitor, null, tint = if (links.isEmpty()) bd.accent else bd.text2, size = 16.dp)
        HGap(6.dp)
        Text(
            text, style = MaterialTheme.typography.labelMedium, color = if (links.isEmpty()) bd.accent else bd.text2,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp),
        )
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(999.dp)).background(bd.sunken).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BdIcon(R.drawable.ic_search, null, tint = bd.muted, size = 18.dp)
        HGap(10.dp)
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("제목 · 받아 적은 글에서 찾기", style = MaterialTheme.typography.bodyMedium, color = bd.muted)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = bd.text),
                cursorBrush = SolidColor(bd.accent),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "녹음 찾기" },
            )
        }
        if (value.isNotEmpty()) IconAction(R.drawable.ic_close, "찾는 말 지우기", { onChange("") }, tint = bd.muted)
    }
}

@Composable
private fun FilterChips(links: List<PcLink>, selected: String, onSelect: (String) -> Unit) {
    val chips = buildList {
        add(Filter.ALL to "전체")
        if (links.isNotEmpty()) {
            add(Filter.PHONE to "이 휴대폰")
            links.forEach { add(Filter.pc(it.pcId) to it.label) }
            add(Filter.PC_RECORDS to "PC 기록")
        }
    }
    if (chips.size < 2) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        chips.forEach { (id, label) ->
            val on = id == selected
            Surface(
                onClick = { onSelect(id) },
                shape = RoundedCornerShape(999.dp),
                color = if (on) bd.accentSoft else bd.surface,
                border = BorderStroke(1.dp, if (on) bd.accent else bd.lineStrong),
                modifier = Modifier.heightIn(min = 36.dp),
            ) {
                Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) bd.accent else bd.text2, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun PcRecordList(
    records: List<PcRecord>, query: String, loading: Boolean, error: String?,
    onRefresh: () -> Unit, onOpen: (String, String) -> Unit,
) {
    val q = query.trim().lowercase()
    val shown = if (q.isEmpty()) records else records.filter { (it.s.title + "\n" + it.s.preview).lowercase().contains(q) }
    val many = records.map { it.pcId }.distinct().size > 1
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "연결한 PC 에서 받아 적은 기록이에요",
                    style = MaterialTheme.typography.bodySmall, color = bd.muted, modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                IconAction(R.drawable.ic_refresh, "새로 고침", onRefresh, enabled = !loading)
            }
            if (loading && records.isEmpty()) ProgressLine(null)
            error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = bd.warn, modifier = Modifier.padding(4.dp))
            }
            if (!loading && shown.isEmpty()) {
                Text(
                    if (q.isNotEmpty()) "'${query.trim()}' 이(가) 들어간 기록이 없어요" else "PC 에 받아 적은 기록이 없어요",
                    style = MaterialTheme.typography.bodyMedium, color = bd.muted, modifier = Modifier.padding(4.dp),
                )
            }
        }
        items(shown, key = { "${it.pcId}/${it.s.id}" }) { p ->
            BdCard(Modifier.fillMaxWidth(), onClick = { onOpen(p.pcId, p.s.id) }) {
                Text(p.s.title.ifEmpty { p.s.startedAt }, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Gap(4.dp)
                Text(
                    listOfNotNull(
                        p.s.startedAt, fmtDuration(p.s.durationMs),
                        p.s.speakers.takeIf { it > 0 }?.let { "${it}명" }, p.pcLabel.takeIf { many },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted,
                )
                if (p.s.preview.isNotBlank()) {
                    Gap(6.dp)
                    Text(p.s.preview, style = MaterialTheme.typography.bodyMedium, color = bd.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun RecordingRow(
    r: Recording,
    preview: String? = null,
    pcLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = "다시 보내기",
    onClick: () -> Unit,
) {
    val named = aiTitle(r.title)
    BdCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Text(
            named ?: "${fmtTime(r.createdAt)} 녹음",
            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (named != null) bd.text else bd.text2,
        )
        Gap(4.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(
                    fmtTime(r.createdAt).takeIf { named != null }, fmtDuration(r.durationMs), r.templateName,
                    pcLabel?.takeIf { r.state == RecordingState.DONE }?.let { "$it 에서" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (r.marks.isNotEmpty()) {
                BdIcon(R.drawable.ic_star_filled, "중요 표시 ${r.marks.size}곳", tint = bd.warn, size = 13.dp)
                Text(" ${r.marks.size}", style = MaterialTheme.typography.labelSmall.merge(Tabular), color = bd.warn)
                HGap(8.dp)
            }
            StateText(r)
        }
        preview?.takeIf { r.state == RecordingState.DONE }?.let {
            Gap(6.dp)
            Text(it, style = MaterialTheme.typography.bodyMedium, color = bd.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (r.busy) {
            Gap(8.dp)
            ProgressLine(if (r.state == RecordingState.SENT_TO_PC && r.progress == 0) null else r.progress)
        }
        r.message?.let {
            Gap(6.dp)
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (r.state == RecordingState.FAILED) bd.rec else bd.text2)
        }
        onRetry?.let {
            Gap(2.dp)
            QuietButton(retryLabel, it)
        }
    }
}

/**
 * 아래 녹음 자리: 쉴 때는 녹음 버튼(과 PC 로 저절로 보낼 때 녹음 종류),
 * 녹음 중 화면을 접어 두었으면 '녹음 중' 줄 — 누르면 녹음 화면을 다시 편다
 */
@Composable
internal fun RecordDock(
    rec: RecorderState, onRecord: () -> Unit,
    auto: AutoSend? = null, onKind: (id: String, name: String) -> Unit = { _, _ -> },
    onExpand: () -> Unit = {},
) {
    Surface(color = bd.bg) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(color = bd.line)
            if (rec is RecorderState.Recording) {
                var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                LaunchedEffect(rec.id) {
                    while (true) {
                        now = SystemClock.elapsedRealtime()
                        delay(250)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().clickable(onClick = onExpand).padding(horizontal = 20.dp, vertical = 14.dp)
                        .semantics { contentDescription = "녹음 화면 펼치기" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (rec.paused) bd.muted else bd.rec))
                    HGap(10.dp)
                    Text(
                        if (rec.paused) "잠시 멈췄어요" else "녹음 중이에요",
                        style = MaterialTheme.typography.titleSmall, color = if (rec.paused) bd.text2 else bd.rec,
                        modifier = Modifier.weight(1f),
                    )
                    Text(fmtClock(rec.elapsed(now)), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = bd.text)
                    HGap(6.dp)
                    BdIcon(R.drawable.ic_chevron_up, null, tint = bd.muted, size = 18.dp)
                }
            } else {
                Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    auto?.let { a ->
                        AutoSendLine(a, onKind)
                        Gap(6.dp)
                    }
                    RecordButton(false, onRecord)
                }
            }
        }
    }
}

/** 녹음 종류 고르기 + 끝나면 보낼 PC — 녹음 중에도 바꿀 수 있다(끝날 때 고른 종류로 보낸다) */
@Composable
internal fun AutoSendLine(a: AutoSend, onKind: (String, String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = a.kinds.firstOrNull { it.id == a.kindId }?.name ?: a.kindName
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (a.kinds.isNotEmpty()) {
            Box {
                Text(
                    "녹음 종류 · ${current ?: "PC 의 기본 종류"} ▾",
                    style = MaterialTheme.typography.bodyMedium, color = bd.accent,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = true }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
                DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.background(bd.elev)) {
                    a.kinds.forEach { k ->
                        DropdownMenuItem(
                            text = { Text(k.name, color = if (k.id == a.kindId) bd.accent else bd.text) },
                            onClick = { open = false; onKind(k.id, k.name) },
                        )
                    }
                }
            }
        }
        a.pcLabel?.let {
            Text("끝나면 $it 로 보내요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
        }
    }
}
