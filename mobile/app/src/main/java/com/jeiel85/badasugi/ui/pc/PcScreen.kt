package com.jeiel85.badasugi.ui.pc

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.link.PairPayload
import com.jeiel85.badasugi.link.PcClient
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.ui.SummaryView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.update
import com.jeiel85.badasugi.link.PcInfo
import com.jeiel85.badasugi.link.PcSession
import com.jeiel85.badasugi.link.PcSessionSummary
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.HGap
import com.jeiel85.badasugi.ui.IconAction
import com.jeiel85.badasugi.ui.NoteBox
import com.jeiel85.badasugi.ui.PrimaryButton
import com.jeiel85.badasugi.ui.ProgressLine
import com.jeiel85.badasugi.ui.QuietButton
import com.jeiel85.badasugi.ui.SecondaryButton
import com.jeiel85.badasugi.ui.SectionLabel
import com.jeiel85.badasugi.ui.SpeakerDot
import com.jeiel85.badasugi.ui.Tabular
import com.jeiel85.badasugi.ui.TopBar
import com.jeiel85.badasugi.ui.fmtClock
import com.jeiel85.badasugi.ui.fmtDuration
import com.jeiel85.badasugi.ui.theme.bd
import com.jeiel85.badasugi.ui.theme.speakerColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** 연결한 PC 하나의 지금 상태 */
data class PcStatus(val info: PcInfo? = null, val error: String? = null, val loading: Boolean = false)

class PcViewModel(private val c: AppContainer) : ViewModel() {
    val links = c.pc.links
    val defaultId = c.pc.defaultId
    val routes = c.pc.routes
    val kinds = c.pc.kinds
    val kindsByPc = c.pc.kindsByPc
    val pending = c.pendingPair
    val pairing = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val status = MutableStateFlow<Map<String, PcStatus>>(emptyMap())
    /** 회의 기록을 보여 줄 PC (null = 먼저 고를 PC) */
    val selected = MutableStateFlow<String?>(null)
    val sessions = MutableStateFlow<List<PcSessionSummary>>(emptyList())
    val sessionsError = MutableStateFlow<String?>(null)
    val loadingSessions = MutableStateFlow(false)
    /** 이미 연결한 PC 가 있을 때 하나 더 연결하는 중 */
    val adding = MutableStateFlow(false)

    fun shownPc(): PcLink? = c.pc.get(selected.value) ?: c.pc.preferred()

    fun offer(raw: String): Boolean {
        val p = PairPayload.fromLink(raw)
        if (p == null) {
            message.value = "받아쓰기 연결 QR 이 아니에요 — PC 의 '휴대폰 연결'에서 보이는 QR 을 읽어 주세요"
            return false
        }
        if (p.version > PairPayload.PROTOCOL) {
            message.value = "PC 의 받아쓰기가 더 새 버전이에요 — 휴대폰 앱을 업데이트해 주세요"
            return false
        }
        c.pendingPair.value = p
        return true
    }

    fun dismissPending() { c.pendingPair.value = null }

    fun pair() {
        val p = c.pendingPair.value ?: return
        if (pairing.value) return
        pairing.value = true
        viewModelScope.launch {
            try {
                val (l, names) = PcClient.pair(c.http, p, c.settings.deviceId)
                c.pc.save(l)
                c.pc.get(l.pcId)?.let { c.syncNames(it, names) }
                // 새로 연결한 PC 에도 알림 구독을 (다시 연결하면 PC 가 예전 구독을 지운다)
                c.syncPush(l)
                c.pendingPair.value = null
                adding.value = false
                selected.value = l.pcId
                message.value = "${l.label} 에 연결했어요"
                refresh()
            } catch (e: IOException) {
                message.value = e.message ?: "연결하지 못했어요"
            } catch (e: IllegalArgumentException) {
                message.value = e.message ?: "연결하지 못했어요"
            } finally {
                pairing.value = false
            }
        }
    }

    fun select(pcId: String) {
        if (selected.value == pcId) return
        selected.value = pcId
        sessions.value = emptyList()
        loadSessions()
    }

    /** 모든 PC 의 상태와, 보고 있는 PC 의 회의 기록을 다시 가져온다 */
    fun refresh() {
        c.pc.links.value.forEach { l ->
            if (status.value[l.pcId]?.loading == true) return@forEach
            status.update { it + (l.pcId to (it[l.pcId] ?: PcStatus()).copy(loading = true)) }
            viewModelScope.launch {
                val s = try {
                    val i = c.clientFor(l).info()
                    c.pc.rememberVersion(l.pcId, i.version, i.pcName)
                    c.pc.get(l.pcId)?.let {
                        c.syncNames(it, i.names)
                        // 닿지 않던 PC 가 닿게 되면 알림 구독도 따라잡는다
                        c.ensurePush(it)
                    }
                    PcStatus(info = i)
                } catch (e: IOException) {
                    PcStatus(error = e.message ?: "PC 에 닿지 않아요")
                }
                status.update { it + (l.pcId to s) }
            }
        }
        viewModelScope.launch { c.refreshKinds() }
        loadSessions()
    }

    private fun loadSessions() {
        val l = shownPc() ?: return
        loadingSessions.value = true
        viewModelScope.launch {
            try {
                val list = c.clientFor(l).sessions(50)
                if (shownPc()?.pcId == l.pcId) {
                    sessions.value = list
                    sessionsError.value = null
                }
            } catch (e: IOException) {
                if (shownPc()?.pcId == l.pcId) {
                    sessions.value = emptyList()
                    sessionsError.value = e.message ?: "PC 에 닿지 않아요"
                }
            } finally {
                loadingSessions.value = false
            }
        }
    }

    /** 기본 PC 를 바꿔도 보고 있는 PC(와 그 회의 기록)는 그대로 둔다 */
    fun makeDefault(pcId: String) {
        if (selected.value == null) selected.value = shownPc()?.pcId
        c.pc.setDefault(pcId)
    }

    fun route(kind: String, pcId: String?) = c.pc.setRoute(kind, pcId)

    val myName = c.pc.myName

    fun rename(pcId: String, name: String) {
        viewModelScope.launch { c.renamePc(pcId, name)?.let { message.value = it } }
    }

    fun renameSelf(name: String) {
        viewModelScope.launch { c.renameSelf(name) }
    }

    /** 연결 끊기 — PC 에서도 이 휴대폰을 지운다. PC 에 닿지 않아도 휴대폰 쪽은 끊는다 */
    fun unpair(pcId: String) {
        val l = c.pc.get(pcId) ?: return
        viewModelScope.launch {
            val reached = runCatching { c.clientFor(l).unpair() }.isSuccess
            c.pc.remove(pcId)
            status.update { it - pcId }
            if (selected.value == pcId) {
                selected.value = null
                sessions.value = emptyList()
                loadSessions()
            }
            message.value = if (reached) "${l.label} 와 연결을 끊었어요" else "휴대폰에서 연결을 끊었어요 — ${l.label} 의 '휴대폰 연결'에서도 지워 주세요"
        }
    }
}

@Composable
fun PcScreen(c: AppContainer, onOpenSession: (pcId: String, sessionId: String) -> Unit) {
    val vm: PcViewModel = viewModel { PcViewModel(c) }
    val links by vm.links.collectAsState()
    val defaultId by vm.defaultId.collectAsState()
    val routes by vm.routes.collectAsState()
    val kinds by vm.kinds.collectAsState()
    val kindsByPc by vm.kindsByPc.collectAsState()
    val pending by vm.pending.collectAsState()
    val pairing by vm.pairing.collectAsState()
    val message by vm.message.collectAsState()
    val status by vm.status.collectAsState()
    val selectedId by vm.selected.collectAsState()
    val sessions by vm.sessions.collectAsState()
    val sessionsError by vm.sessionsError.collectAsState()
    val loading by vm.loadingSessions.collectAsState()
    val adding by vm.adding.collectAsState()
    val context = LocalContext.current
    var confirmUnpair by remember { mutableStateOf<PcLink?>(null) }
    var renaming by remember { mutableStateOf<PcLink?>(null) }
    var renamingSelf by remember { mutableStateOf(false) }
    val myName by vm.myName.collectAsState()

    val shown = links.firstOrNull { it.pcId == selectedId } ?: links.firstOrNull { it.pcId == defaultId } ?: links.firstOrNull()
    LaunchedEffect(links.map { it.pcId }) { if (links.isNotEmpty()) vm.refresh() }
    val onScan = { scan(context, onError = { vm.message.value = "QR 을 읽지 못했어요 — 아래에 연결 주소를 붙여 넣어 주세요" }) { vm.offer(it) } }

    Column(Modifier.fillMaxSize()) {
        TopBar("PC") {
            if (links.isNotEmpty()) IconAction(R.drawable.ic_refresh, "새로 고침", { vm.refresh() }, enabled = !loading)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            pending?.let { p ->
                item { PendingCard(p, pairing, onPair = vm::pair, onCancel = vm::dismissPending) }
            }
            if (links.isEmpty()) {
                if (pending == null) item { ConnectCard(onScan = onScan, onPaste = { vm.offer(it) }) }
            } else {
                item {
                    SectionLabel("연결한 PC")
                    BdCard(Modifier.fillMaxWidth()) {
                        links.forEachIndexed { i, l ->
                            if (i > 0) HorizontalDivider(Modifier.padding(vertical = 10.dp), color = bd.line)
                            PcRow(
                                l, status[l.pcId] ?: PcStatus(loading = true),
                                shown = links.size > 1 && l.pcId == shown?.pcId,
                                onClick = { vm.select(l.pcId) },
                                onRename = { renaming = l },
                                onUnpair = { confirmUnpair = l },
                            )
                        }
                    }
                }
                if (links.any { it.sharesNames }) item {
                    SelfNameRow(myName, onRename = { renamingSelf = true })
                }
                if (pending == null) item {
                    if (adding) ConnectCard(onScan = onScan, onPaste = { vm.offer(it) }, onCancel = { vm.adding.value = false })
                    else SecondaryButton("PC 하나 더 연결하기", { vm.adding.value = true })
                }
                if (links.size > 1) item {
                    Gap(6.dp)
                    KindRoutesCard(
                        links, kinds, kindsByPc, routes,
                        fallback = links.firstOrNull { it.pcId == defaultId } ?: links.first(),
                        onRoute = vm::route, onFallback = vm::makeDefault,
                    )
                }
                item {
                    Gap(6.dp)
                    SectionLabel((if (links.size > 1) "${shown?.label ?: "PC"} 의 " else "PC 의 ") + "회의 기록")
                    if (loading && sessions.isEmpty()) ProgressLine(null)
                    else if (sessions.isEmpty()) {
                        Text(sessionsError ?: "PC 에 받아 적은 기록이 없어요", style = MaterialTheme.typography.bodyMedium, color = bd.muted, modifier = Modifier.padding(4.dp))
                    }
                }
                items(sessions, key = { it.id }) { s ->
                    BdCard(Modifier.fillMaxWidth(), onClick = { shown?.let { onOpenSession(it.pcId, s.id) } }) {
                        Text(s.title.ifEmpty { s.startedAt }, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Gap(4.dp)
                        Text(
                            "${s.startedAt} · ${fmtDuration(s.durationMs)}" + (if (s.speakers > 0) " · ${s.speakers}명" else ""),
                            style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted,
                        )
                        if (s.preview.isNotBlank()) {
                            Gap(6.dp)
                            Text(s.preview, style = MaterialTheme.typography.bodyMedium, color = bd.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }

    message?.let { m ->
        AlertDialog(
            onDismissRequest = { vm.message.value = null },
            text = { Text(m) },
            confirmButton = { QuietButton("확인", { vm.message.value = null }) },
            containerColor = bd.elev,
        )
    }
    renaming?.let { l ->
        RenameDialog(l, onSave = { vm.rename(l.pcId, it); renaming = null }, onDismiss = { renaming = null })
    }
    if (renamingSelf) {
        SelfNameDialog(myName, onSave = { vm.renameSelf(it); renamingSelf = false }, onDismiss = { renamingSelf = false })
    }
    confirmUnpair?.let { l ->
        AlertDialog(
            onDismissRequest = { confirmUnpair = null },
            title = { Text("${l.label} 와 연결을 끊을까요?") },
            text = { Text("다시 보내려면 그 PC 의 QR 로 다시 연결해야 해요. 이미 보낸 기록은 PC 에 남아요.") },
            confirmButton = { QuietButton("연결 끊기", { confirmUnpair = null; vm.unpair(l.pcId) }, danger = true) },
            dismissButton = { QuietButton("그만두기", { confirmUnpair = null }) },
            containerColor = bd.elev,
        )
    }
}

/** 연결한 PC 한 줄: 이름(별명이면 PC 이름도) · 상태 · (여러 대면) 회의 기록 고르기 */
@Composable
internal fun PcRow(
    l: PcLink, s: PcStatus, shown: Boolean,
    onClick: () -> Unit, onRename: () -> Unit, onUnpair: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
            .background(if (shown) bd.accentSoft else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(l.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // 붙인 이름이면 원래 이름도 (이름을 함께 쓰는 PC 는 컴퓨터 이름, 예전 PC 는 PC 가 알려 준 이름)
        val original = if (l.sharesNames) l.hostName else if (l.alias != null) l.pcName else ""
        if (original.isNotEmpty() && original != l.label) {
            Text(original, style = MaterialTheme.typography.bodySmall, color = bd.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Gap(2.dp)
        val text = when {
            s.info != null -> buildString {
                append("연결됐어요")
                s.info.version.takeIf { it.isNotEmpty() }?.let { append(" · v$it") }
                if (s.info.recording) append(" · 녹음 중")
            }
            s.loading -> "PC 를 찾는 중이에요"
            else -> s.error ?: "PC 에 닿지 않아요"
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (s.info != null) bd.ok else bd.muted)
        s.info?.engineProblem?.let {
            Gap(2.dp)
            Text(it, style = MaterialTheme.typography.bodySmall, color = bd.warn)
        }
        Row {
            QuietButton(if (l.sharesNames) "이름 바꾸기" else "별명", onRename)
            QuietButton("연결 끊기", onUnpair, danger = true)
        }
    }
}
@Composable
private fun PendingCard(p: PairPayload, pairing: Boolean, onPair: () -> Unit, onCancel: () -> Unit) {
    BdCard(Modifier.fillMaxWidth()) {
        Text("${p.pcName} 에 연결할까요?", style = MaterialTheme.typography.titleSmall)
        Gap(4.dp)
        Text(
            "연결하면 이 휴대폰의 녹음을 PC 로 보내 받아 적고, PC 의 회의 기록을 볼 수 있어요. PC 와 휴대폰 모두 Tailscale 을 켜 두어야 해요.",
            style = MaterialTheme.typography.bodySmall, color = bd.text2,
        )
        if (pairing) { Gap(10.dp); ProgressLine(null) }
        Gap(12.dp)
        Row {
            PrimaryButton(if (pairing) "연결하는 중" else "연결하기", onPair, enabled = !pairing)
            HGap(8.dp)
            SecondaryButton("그만두기", onCancel, enabled = !pairing)
        }
    }
}

@Composable
private fun ConnectCard(onScan: () -> Unit, onPaste: (String) -> Unit, onCancel: (() -> Unit)? = null) {
    var text by remember { mutableStateOf("") }
    BdCard(Modifier.fillMaxWidth()) {
        Text(if (onCancel != null) "PC 를 하나 더 연결해요" else "PC 와 연결해요", style = MaterialTheme.typography.titleSmall)
        Gap(4.dp)
        Text(
            if (onCancel != null) "집 · 회사처럼 PC 가 여러 대면 모두 연결해 두고, 보낼 때 고를 수 있어요. 그 PC 받아쓰기의 설정 → '휴대폰 연결'에서 QR 을 띄운 뒤 읽어 주세요."
            else "PC 받아쓰기의 설정 → '휴대폰 연결'에서 QR 을 띄운 뒤 읽어 주세요. 연결하면 녹음을 PC 로 보내 받아 적고 요약까지 받을 수 있어요.",
            style = MaterialTheme.typography.bodySmall, color = bd.text2,
        )
        Gap(12.dp)
        Row {
            PrimaryButton("QR 읽기", onScan)
            onCancel?.let { HGap(8.dp); SecondaryButton("그만두기", it) }
        }
        Gap(16.dp)
        Text("QR 을 읽을 수 없으면 연결 주소를 붙여 넣어요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
        Gap(6.dp)
        OutlinedTextField(
            value = text, onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("https://jeiel85.github.io/badasugi/pair.html#…", color = bd.muted) },
            shape = RoundedCornerShape(9.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = bd.accent, unfocusedBorderColor = bd.lineStrong,
                focusedContainerColor = bd.sunken, unfocusedContainerColor = bd.sunken,
            ),
        )
        Gap(8.dp)
        SecondaryButton("이 주소로 연결", { if (text.isNotBlank()) onPaste(text) }, enabled = text.isNotBlank())
    }
}

/** Google 코드 스캐너 — 카메라 권한 없이 Play 서비스 화면으로 QR 을 읽는다 */
private fun scan(context: Context, onError: () -> Unit, onResult: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { code -> code.rawValue?.let(onResult) }
        .addOnFailureListener { onError() }
}

/** PC 의 회의 기록 하나 */
class PcSessionViewModel(private val c: AppContainer, private val pcId: String, private val id: String) : ViewModel() {
    val session = MutableStateFlow<PcSession?>(null)
    val error = MutableStateFlow<String?>(null)

    init { load() }

    fun load() {
        val client = c.pcClient(pcId) ?: run { error.value = "연결을 끊은 PC 예요"; return }
        error.value = null
        viewModelScope.launch {
            try {
                session.value = client.session(id)
            } catch (e: IOException) {
                error.value = e.message ?: "기록을 가져오지 못했어요"
            }
        }
    }
}

@Composable
fun PcSessionScreen(c: AppContainer, pcId: String, id: String, onBack: () -> Unit) {
    val vm: PcSessionViewModel = viewModel(key = "pc-session-$pcId-$id") { PcSessionViewModel(c, pcId, id) }
    val s by vm.session.collectAsState()
    val error by vm.error.collectAsState()
    Surface(Modifier.fillMaxSize(), color = bd.bg) {
        Column(Modifier.fillMaxSize()) {
            TopBar(s?.title?.ifEmpty { null } ?: "PC 의 기록", onBack = onBack)
            val cur = s
            when {
                error != null -> Column(Modifier.padding(24.dp)) {
                    Text(error.orEmpty(), color = bd.muted)
                    Gap(12.dp)
                    SecondaryButton("다시 해 보기", { vm.load() })
                }
                cur == null -> Column(Modifier.padding(24.dp)) { ProgressLine(null) }
                else -> LazyColumn(
                    Modifier.fillMaxSize().navigationBarsPadding(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                ) {
                    item {
                        Text("${cur.startedAt} · ${fmtDuration(cur.durationMs)}" + (cur.engine?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted)
                        Gap(12.dp)
                    }
                    cur.summary?.takeIf { it.isNotBlank() }?.let { sum ->
                        item {
                            SectionLabel("요약")
                            SummaryView(sum)
                            Gap(20.dp)
                        }
                    }
                    item { SectionLabel("받아 적은 글") }
                    itemsIndexed(cur.lines) { i, l ->
                        val showSpeaker = l.speaker != null && l.speaker != cur.lines.getOrNull(i - 1)?.speaker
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
                                Text(fmtClock(l.startMs), style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted,
                                    modifier = Modifier.width(52.dp).padding(top = 4.dp))
                                SelectionContainer(Modifier.weight(1f)) { Text(l.text, style = MaterialTheme.typography.bodyLarge) }
                            }
                        }
                        HorizontalDivider(color = bd.line)
                    }
                }
            }
        }
    }
}
