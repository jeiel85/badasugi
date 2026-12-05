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
import com.jeiel85.badasugi.data.Recording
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
import com.jeiel85.badasugi.ui.fmtClock
import com.jeiel85.badasugi.ui.fmtDate
import com.jeiel85.badasugi.ui.fmtDuration
import com.jeiel85.badasugi.ui.theme.bd
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    val recordings = c.recordings.all
    val recorder = c.recorder.state
    val recorderError = c.recorder.error
    val ask = c.askAfterRecord
    val pcLink = c.pc.link

    fun start(context: Context) = c.recorder.start(context)
    fun stop(context: Context) = c.recorder.stop(context)
    fun clearError() { c.recorder.error.value = null }

    fun transcribe(id: String) { c.askAfterRecord.value = null; c.jobs.transcribe(id) }
    fun send(id: String) { c.askAfterRecord.value = null; c.jobs.upload(id) }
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
    val link by vm.pcLink.collectAsState()
    val error by vm.recorderError.collectAsState()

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
            item { RecorderCard(rec, ::onRecordClick) }
            item {
                Gap(6.dp)
                SectionLabel("녹음")
            }
            if (list.isEmpty()) {
                item {
                    Text(
                        "아직 녹음이 없어요. 위 버튼을 눌러 회의를 녹음해 보세요.",
                        style = MaterialTheme.typography.bodyMedium, color = bd.muted,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
            items(list, key = { it.id }) { r -> RecordingRow(r) { onOpen(r.id) } }
        }
    }

    ask?.let { id ->
        val r = list.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = { vm.later() },
            title = { Text("어떻게 받아 적을까요?") },
            text = {
                Text(
                    (r?.title?.let { "$it · " } ?: "") +
                        if (link != null) "휴대폰에서 바로 받아 적거나, 연결한 PC(${link?.pcName})로 보내 받아 적을 수 있어요."
                        else "휴대폰에서 받아 적어요. PC 탭에서 PC 를 연결하면 PC 로도 보낼 수 있어요.",
                )
            },
            confirmButton = {
                Row {
                    if (link != null) QuietButton("PC로 보내기", { vm.send(id) })
                    QuietButton("휴대폰에서", { vm.transcribe(id) })
                }
            },
            dismissButton = { QuietButton("나중에", { vm.later() }) },
            containerColor = bd.elev,
        )
    }
    error?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.clearError() },
            text = { Text(msg) },
            confirmButton = { QuietButton("확인", { vm.clearError() }) },
            containerColor = bd.elev,
        )
    }
}

@Composable
private fun RecorderCard(rec: RecorderState, onClick: () -> Unit) {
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
        }
    }
}

@Composable
private fun RecordingRow(r: Recording, onClick: () -> Unit) {
    BdCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Gap(2.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${fmtDate(r.createdAt)} · ${fmtDuration(r.durationMs)}",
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
