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

class PcViewModel(private val c: AppContainer) : ViewModel() {
    val link = c.pc.link
    val pending = c.pendingPair
    val pairing = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val info = MutableStateFlow<PcInfo?>(null)
    val infoError = MutableStateFlow<String?>(null)
    val sessions = MutableStateFlow<List<PcSessionSummary>>(emptyList())
    val loading = MutableStateFlow(false)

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
                val l = PcClient.pair(c.http, p, c.settings.deviceId)
                c.pc.save(l)
                c.pendingPair.value = null
                message.value = "${l.pcName} 에 연결했어요"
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

    fun refresh() {
        val client = c.pcClient() ?: return
        if (loading.value) return
        loading.value = true
        viewModelScope.launch {
            try {
                val i = client.info()
                info.value = i
                infoError.value = null
                c.pc.rememberVersion(i.version, i.pcName)
                sessions.value = client.sessions(50)
            } catch (e: IOException) {
                info.value = null
                infoError.value = e.message ?: "PC 에 닿지 않아요"
            } finally {
                loading.value = false
            }
        }
    }

    /** 연결 끊기 — PC 에서도 이 휴대폰을 지운다. PC 에 닿지 않아도 휴대폰 쪽은 끊는다 */
    fun unpair() {
        val client = c.pcClient()
        viewModelScope.launch {
            val reached = client?.let { runCatching { it.unpair() }.isSuccess } ?: false
            c.pc.clear()
            info.value = null
            sessions.value = emptyList()
            message.value = if (reached) "연결을 끊었어요" else "휴대폰에서 연결을 끊었어요 — PC 의 '휴대폰 연결'에서도 지워 주세요"
        }
    }
}

@Composable
fun PcScreen(c: AppContainer, onOpenSession: (String) -> Unit) {
    val vm: PcViewModel = viewModel { PcViewModel(c) }
    val link by vm.link.collectAsState()
    val pending by vm.pending.collectAsState()
    val pairing by vm.pairing.collectAsState()
    val message by vm.message.collectAsState()
    val info by vm.info.collectAsState()
    val infoError by vm.infoError.collectAsState()
    val sessions by vm.sessions.collectAsState()
    val loading by vm.loading.collectAsState()
    val context = LocalContext.current
    var confirmUnpair by remember { mutableStateOf(false) }

    LaunchedEffect(link?.pcId) { if (link != null) vm.refresh() }

    Column(Modifier.fillMaxSize()) {
        TopBar("PC") {
            if (link != null) IconAction(R.drawable.ic_refresh, "새로 고침", { vm.refresh() }, enabled = !loading)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            pending?.let { p ->
                item { PendingCard(p, pairing, onPair = vm::pair, onCancel = vm::dismissPending) }
            }
            val l = link
            if (l == null) {
                if (pending == null) item { ConnectCard(onScan = { scan(context, onError = { vm.message.value = "QR 을 읽지 못했어요 — 아래에 연결 주소를 붙여 넣어 주세요" }) { vm.offer(it) } }, onPaste = { vm.offer(it) }) }
            } else {
                item {
                    BdCard(Modifier.fillMaxWidth()) {
                        Text(l.pcName.ifEmpty { "내 PC" }, style = MaterialTheme.typography.titleSmall)
                        Gap(2.dp)
                        val status = when {
                            loading && info == null -> "PC 를 찾는 중이에요"
                            info != null -> buildString {
                                append("연결됐어요")
                                info?.version?.takeIf { it.isNotEmpty() }?.let { append(" · v$it") }
                                if (info?.recording == true) append(" · 녹음 중")
                            }
                            else -> infoError ?: "PC 에 닿지 않아요"
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall, color = if (info != null) bd.ok else bd.muted)
                        info?.engineProblem?.let {
                            Gap(4.dp)
                            Text(it, style = MaterialTheme.typography.bodySmall, color = bd.warn)
                        }
                        if (loading) { Gap(8.dp); ProgressLine(null) }
                        Gap(12.dp)
                        Row {
                            SecondaryButton("연결 끊기", { confirmUnpair = true }, danger = true)
                        }
                    }
                }
                item {
                    Gap(6.dp)
                    SectionLabel("PC 의 회의 기록")
                    if (sessions.isEmpty() && !loading) {
                        Text("PC 에 받아 적은 기록이 없어요", style = MaterialTheme.typography.bodyMedium, color = bd.muted, modifier = Modifier.padding(4.dp))
                    }
                }
                items(sessions, key = { it.id }) { s ->
                    BdCard(Modifier.fillMaxWidth(), onClick = { onOpenSession(s.id) }) {
                        Text(s.title.ifEmpty { s.startedAt }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Gap(2.dp)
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
    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("PC 연결을 끊을까요?") },
            text = { Text("다시 보내려면 PC 의 QR 로 다시 연결해야 해요. 이미 보낸 기록은 PC 에 남아요.") },
            confirmButton = { QuietButton("연결 끊기", { confirmUnpair = false; vm.unpair() }, danger = true) },
            dismissButton = { QuietButton("그만두기", { confirmUnpair = false }) },
            containerColor = bd.elev,
        )
    }
}

@Composable
private fun PendingCard(p: PairPayload, pairing: Boolean, onPair: () -> Unit, onCancel: () -> Unit) {
    BdCard(Modifier.fillMaxWidth()) {
        Text("${p.pcName} 에 연결할까요?", style = MaterialTheme.typography.titleSmall)
        Gap(4.dp)
        Text(
            "연결하면 이 휴대폰의 녹음을 PC 로 보내 받아 적고, PC 의 회의 기록을 볼 수 있어요. PC 와 같은 Wi-Fi 에 있어야 해요.",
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
private fun ConnectCard(onScan: () -> Unit, onPaste: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    BdCard(Modifier.fillMaxWidth()) {
        Text("PC 와 연결해요", style = MaterialTheme.typography.titleSmall)
        Gap(4.dp)
        Text(
            "PC 받아쓰기의 설정 → '휴대폰 연결'에서 QR 을 띄운 뒤 읽어 주세요. 연결하면 녹음을 PC 로 보내 받아 적을 수 있어요.",
            style = MaterialTheme.typography.bodySmall, color = bd.text2,
        )
        Gap(12.dp)
        PrimaryButton("QR 읽기", onScan)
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
class PcSessionViewModel(private val c: AppContainer, private val id: String) : ViewModel() {
    val session = MutableStateFlow<PcSession?>(null)
    val error = MutableStateFlow<String?>(null)

    init { load() }

    fun load() {
        val client = c.pcClient() ?: run { error.value = "연결한 PC 가 없어요"; return }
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
fun PcSessionScreen(c: AppContainer, id: String, onBack: () -> Unit) {
    val vm: PcSessionViewModel = viewModel(key = "pc-session-$id") { PcSessionViewModel(c, id) }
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
                            NoteBox { SelectionContainer { Text(sum, style = MaterialTheme.typography.bodyMedium) } }
                            Gap(16.dp)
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
