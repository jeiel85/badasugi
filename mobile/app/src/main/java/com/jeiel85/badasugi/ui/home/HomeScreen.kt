package com.jeiel85.badasugi.ui.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jeiel85.badasugi.AppContainer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.draw.clip
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.link.KindRoutes
import com.jeiel85.badasugi.link.PcTemplate
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.record.RecorderState
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.Gap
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.jeiel85.badasugi.ui.theme.bd
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    fun chooseKind(id: String, name: String) = c.chooseKind(id, name)
    fun refreshKinds() = viewModelScope.launch { c.refreshKinds() }

    fun start(context: Context) = c.recorder.start(context)
    fun stop(context: Context) = c.recorder.stop(context)
    fun clearError() { c.recorder.error.value = null }

    fun transcribe(id: String) { c.askAfterRecord.value = null; c.jobs.transcribe(id) }

    fun later() { c.askAfterRecord.value = null }

    /** 화면이 보이는 동안 PC 쪽 진행을 자주 가져온다 */
    fun syncNow() = viewModelScope.launch { c.pcSync.syncOnce() }
}

@Composable
fun HomeScreen(c: AppContainer, onOpen: (String) -> Unit) {
    val vm: HomeViewModel = viewModel { HomeViewModel(c) }
    val context = LocalContext.current
    val list by vm.recordings.collectAsState()
    val rec by vm.recorder.collectAsState()
    val ask by vm.ask.collectAsState()
    val links by vm.pcLinks.collectAsState()
    val error by vm.recorderError.collectAsState()
    var sendId by rememberSaveable { mutableStateOf<String?>(null) }
    val settings by vm.settings.collectAsState()
    val kinds by vm.kinds.collectAsState()
    val routes by vm.routes.collectAsState()
    val defaultPc by vm.defaultPc.collectAsState()
    // PC 로 저절로 보내면 녹음 화면에서 종류를 고른다 — 그 종류에 정해 둔 PC 로 간다
    val autoPc = settings.afterRecord == AfterRecord.PC && links.isNotEmpty()
    LaunchedEffect(autoPc, links.map { it.pcId }) { if (autoPc) vm.refreshKinds() }
    val autoSend = if (!autoPc) null else AutoSend(
        kinds = kinds,
        kindId = settings.lastTemplate,
        kindName = settings.lastTemplateName,
        pcLabel = KindRoutes.pcFor(
            settings.lastTemplate, routes, links.map { it.pcId },
            (links.firstOrNull { it.pcId == defaultPc } ?: links.first()).pcId,
        ).let { id -> links.firstOrNull { it.pcId == id }?.label },
    )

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
            vm.stop(context)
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
        TopBar("받아쓰기")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { RecorderCard(rec, ::onRecordClick, autoSend, vm::chooseKind) }
            if (list.isEmpty()) {
                item {
                    Gap(6.dp)
                    Text(
                        "아직 녹음이 없어요. 위 버튼을 눌러 회의 · 대화 · 모임을 녹음해 보세요.",
                        style = MaterialTheme.typography.bodyMedium, color = bd.muted,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
            // 날짜별로 묶는다 — 줄에는 시각만
            list.groupBy { dayLabel(it.createdAt) }.forEach { (day, rs) ->
                item(key = "day-$day") {
                    Gap(6.dp)
                    SectionLabel(day)
                }
                items(rs, key = { it.id }) { r -> RecordingRow(r) { onOpen(r.id) } }
            }
        }
    }

    ask?.let { id ->
        val r = list.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = { vm.later() },
            title = { Text("어떻게 받아 적을까요?") },
            text = {
                Text(
                    when {
                        links.size > 1 -> "휴대폰에서 바로 받아 적거나, 연결한 PC 중 하나로 보내 받아 적고 요약할 수 있어요."
                        links.size == 1 -> "휴대폰에서 바로 받아 적거나, 연결한 PC(${links[0].label})로 보내 받아 적고 요약할 수 있어요."
                        else -> "휴대폰에서 받아 적어요. PC 탭에서 PC 를 연결하면 PC 로 보내 요약까지 받을 수 있어요."
                    },
                )
            },
            confirmButton = {
                Row {
                    if (links.isNotEmpty()) QuietButton("PC로 보내기", { vm.later(); sendId = id })
                    QuietButton("휴대폰에서", { vm.transcribe(id) })
                }
            },
            dismissButton = { QuietButton("나중에", { vm.later() }) },
            containerColor = bd.elev,
        )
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

/** PC 로 저절로 보낼 때 녹음 화면에 보이는 것: 고를 종류들 · 고른 종류 · 보낼 PC */
internal data class AutoSend(val kinds: List<PcTemplate>, val kindId: String?, val kindName: String?, val pcLabel: String?)

@Composable
internal fun RecorderCard(
    rec: RecorderState, onClick: () -> Unit,
    auto: AutoSend? = null, onKind: (id: String, name: String) -> Unit = { _, _ -> },
) {
    val recording = rec is RecorderState.Recording
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(recording) {
        while (recording) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    val elapsed = (rec as? RecorderState.Recording)?.let { now - it.startedAtElapsed } ?: 0L
    BdCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                fmtClock(elapsed),
                style = MaterialTheme.typography.headlineMedium.merge(Tabular),
                color = if (recording) bd.text else bd.muted,
            )
            Gap(16.dp)
            RecordButton(recording, onClick)
            Gap(14.dp)
            Text(
                if (recording) "녹음 중이에요 — 화면을 꺼도 이어서 녹음해요" else "눌러서 녹음해요",
                style = MaterialTheme.typography.bodySmall, color = bd.muted,
            )
            auto?.let { a ->
                Gap(14.dp)
                AutoSendLine(a, onKind)
            }
        }
    }
}

@Composable
internal fun RecordingRow(r: Recording, onClick: () -> Unit) {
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
                (if (named != null) "${fmtTime(r.createdAt)} · " else "") + fmtDuration(r.durationMs) +
                    (r.templateName?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted,
                modifier = Modifier.weight(1f),
            )
            StateText(r)
        }
        if (r.busy) {
            Gap(8.dp)
            ProgressLine(if (r.state == RecordingState.SENT_TO_PC && r.progress == 0) null else r.progress)
        }
        r.message?.let {
            Gap(6.dp)
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (r.state == RecordingState.FAILED) bd.rec else bd.text2)
        }
    }
}

/** 녹음 종류 고르기 + 끝나면 보낼 PC — 녹음 중에도 바꿀 수 있다(끝날 때 고른 종류로 보낸다) */
@Composable
private fun AutoSendLine(a: AutoSend, onKind: (String, String) -> Unit) {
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
