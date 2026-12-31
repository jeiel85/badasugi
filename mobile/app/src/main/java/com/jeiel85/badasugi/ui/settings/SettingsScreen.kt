package com.jeiel85.badasugi.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkInfo
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.BuildConfig
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.data.Engine
import com.jeiel85.badasugi.data.Settings
import com.jeiel85.badasugi.data.ThemeMode
import com.jeiel85.badasugi.engine.WhisperModel
import com.jeiel85.badasugi.engine.phoneEngineProblem
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.ProgressLine
import com.jeiel85.badasugi.ui.QuietButton
import com.jeiel85.badasugi.ui.SecondaryButton
import com.jeiel85.badasugi.ui.SectionLabel
import com.jeiel85.badasugi.ui.Tabular
import com.jeiel85.badasugi.ui.TopBar
import com.jeiel85.badasugi.ui.fmtBytes
import com.jeiel85.badasugi.ui.pc.PcConnectSection
import com.jeiel85.badasugi.ui.theme.bd
import com.jeiel85.badasugi.update.UpdateSection
import com.jeiel85.badasugi.work.Jobs

class SettingsViewModel(val c: AppContainer) : ViewModel() {
    val settings = c.settings.flow
    val keys = c.secrets.present
    fun update(change: (Settings) -> Settings) = c.settings.update(change)
    fun setKey(e: Engine, key: String?) = c.secrets.setApiKey(e, key)
    fun download(m: WhisperModel) = c.jobs.downloadModel(m)
    fun cancel(m: WhisperModel) = c.jobs.cancelModel(m)
    fun modelWork(m: WhisperModel) = c.jobs.modelWork(m)
}

@Composable
fun SettingsScreen(c: AppContainer, onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel { SettingsViewModel(c) }
    val s by vm.settings.collectAsState()
    val keys by vm.keys.collectAsState()

    // 모델을 받거나 지우면 다시 본다
    val context = LocalContext.current
    val model = WhisperModel.byId(s.localModel)
    val modelWork by remember(model) { vm.modelWork(model) }.collectAsState(initial = null)
    var modelTick by remember { mutableStateOf(0) }
    val modelReady = remember(model, modelWork?.state, modelTick) { model.isReady(context) }
    val phoneProblem = phoneEngineProblem(s, modelReady = { modelReady }, hasKey = { keys[it] == true })

    // 처음 화면을 덮고 터치도 막는다
    Surface(Modifier.fillMaxSize(), color = bd.bg) { Column(Modifier.fillMaxSize()) {
        TopBar("설정", onBack = onBack)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { PcConnectSection(c) }
            item {
                Gap(8.dp)
                SectionLabel("녹음이 끝나면")
                BdCard(Modifier.fillMaxWidth()) {
                    Choice("어떻게 할지 물어봐요", s.afterRecord == AfterRecord.ASK) { vm.update { it.copy(afterRecord = AfterRecord.ASK) } }
                    Choice(
                        "휴대폰에서 받아 적어요", s.afterRecord == AfterRecord.PHONE,
                        phoneProblem?.let { if (s.afterRecord == AfterRecord.PHONE) "$it. 그때까지는 녹음이 끝나면 물어봐요" else "$it (아래에서)" },
                        enabled = phoneProblem == null || s.afterRecord == AfterRecord.PHONE,
                    ) { vm.update { it.copy(afterRecord = AfterRecord.PHONE) } }
                    Choice("PC 로 보내요", s.afterRecord == AfterRecord.PC, "녹음 화면에서 고른 녹음 종류로, 그 종류에 정해 둔 PC 로 보내요(위 'PC 연결'). PC 가 연결돼 있지 않으면 물어봐요") { vm.update { it.copy(afterRecord = AfterRecord.PC) } }
                }
            }
            item {
                Gap(8.dp)
                SectionLabel("휴대폰에서 받아 적기")
                BdCard(Modifier.fillMaxWidth()) {
                    Choice("휴대폰 안에서", s.engine == Engine.LOCAL, "인터넷 없이 돼요. 녹음 길이만큼 시간이 걸릴 수 있어요") { vm.update { it.copy(engine = Engine.LOCAL) } }
                    Choice("Groq", s.engine == Engine.GROQ, "빠르고 정확해요. Groq API 키가 필요해요") { vm.update { it.copy(engine = Engine.GROQ) } }
                    Choice("OpenAI", s.engine == Engine.OPENAI, "OpenAI API 키가 필요해요") { vm.update { it.copy(engine = Engine.OPENAI) } }
                    Divider()
                    Toggle("한국어로 고정", "끄면 말하는 언어를 알아서 찾아요", s.koreanOnly) { on -> vm.update { it.copy(koreanOnly = on) } }
                }
            }
            item {
                Gap(8.dp)
                SectionLabel("휴대폰 안 모델")
                BdCard(Modifier.fillMaxWidth()) {
                    WhisperModel.entries.forEachIndexed { i, m ->
                        if (i > 0) Divider()
                        ModelRow(vm, m, selected = s.localModel == m.id, onDeleted = { modelTick++ }) { vm.update { it.copy(localModel = m.id) } }
                    }
                }
            }
            item {
                Gap(8.dp)
                SectionLabel("API 키")
                BdCard(Modifier.fillMaxWidth()) {
                    KeyRow("Groq", keys[Engine.GROQ] == true) { vm.setKey(Engine.GROQ, it) }
                    Divider()
                    KeyRow("OpenAI", keys[Engine.OPENAI] == true) { vm.setKey(Engine.OPENAI, it) }
                    Gap(8.dp)
                    Text("OpenAI 모델", style = MaterialTheme.typography.bodySmall, color = bd.muted)
                    Settings.OPENAI_MODELS.forEach { m ->
                        Choice(m, s.openAiModel == m) { vm.update { it.copy(openAiModel = m) } }
                    }
                    Gap(4.dp)
                    Text("키는 이 휴대폰 안에서 기기 키로 잠가 두고, 받아 적을 때만 그 회사로 보내요.", style = MaterialTheme.typography.bodySmall, color = bd.muted)
                }
            }
            item {
                Gap(8.dp)
                SectionLabel("PC 로 보낼 때")
                BdCard(Modifier.fillMaxWidth()) {
                    Toggle("요약도 만들어 달라고 해요", "보낼 때마다 바꿀 수 있어요. 요약은 PC 의 요약 설정(AI)을 따라요", s.pcSummarize) { on -> vm.update { it.copy(pcSummarize = on) } }
                    s.lastTemplateName?.let {
                        Gap(4.dp)
                        Text("녹음 종류: 지난번 고른 '$it' — 녹음 화면이나 보낼 때 회의 · 대화 · 교회 소그룹 같은 종류를 골라요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
                    }
                }
            }
            item {
                Gap(8.dp)
                SectionLabel("PC 알림")
                PcAlertsCard(c, s.tellPc) { on -> vm.update { it.copy(tellPc = on) } }
            }
            item {
                Gap(8.dp)
                SectionLabel("화면")
                BdCard(Modifier.fillMaxWidth()) {
                    Choice("휴대폰 설정 따라", s.theme == ThemeMode.SYSTEM, "휴대폰이 다크 모드면 어둡게") { vm.update { it.copy(theme = ThemeMode.SYSTEM) } }
                    Choice("밝게", s.theme == ThemeMode.LIGHT) { vm.update { it.copy(theme = ThemeMode.LIGHT) } }
                    Choice("어둡게", s.theme == ThemeMode.DARK) { vm.update { it.copy(theme = ThemeMode.DARK) } }
                }
            }
            item {
                Gap(8.dp)
                SectionLabel("업데이트")
                BdCard(Modifier.fillMaxWidth()) { UpdateSection() }
            }
            item {
                Gap(8.dp)
                SectionLabel("앱 정보")
                BdCard(Modifier.fillMaxWidth()) {
                    Text("받아쓰기 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium.merge(Tabular))
                    Text(if (BuildConfig.CHANNEL == "play") "Google Play 판" else "GitHub 판", style = MaterialTheme.typography.bodySmall, color = bd.muted)
                }
            }
        }
    } }
}

@Composable
internal fun Divider() = HorizontalDivider(Modifier.padding(vertical = 8.dp), color = bd.line)

@Composable
private fun Choice(label: String, selected: Boolean, note: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled, colors = RadioButtonDefaults.colors(selectedColor = bd.accent, unselectedColor = bd.muted))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = if (enabled) bd.text else bd.muted)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = bd.muted) }
        }
    }
}

@Composable
internal fun Toggle(label: String, note: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = bd.text)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = bd.muted) }
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = bd.onAccent, checkedTrackColor = bd.accent, uncheckedTrackColor = bd.sunken, uncheckedBorderColor = bd.lineStrong, uncheckedThumbColor = bd.muted),
        )
    }
}

@Composable
private fun ModelRow(vm: SettingsViewModel, m: WhisperModel, selected: Boolean, onDeleted: () -> Unit, onSelect: () -> Unit) {
    val context = LocalContext.current
    val workFlow = remember(m) { vm.modelWork(m) }
    val work by workFlow.collectAsState(initial = null)
    var deletedTick by remember { mutableStateOf(0) }
    val running = work?.state == WorkInfo.State.RUNNING || work?.state == WorkInfo.State.ENQUEUED
    // 받기가 끝나면 work 가 바뀌므로 다시 본다
    val ready = remember(work?.state, deletedTick) { m.isReady(context) }
    var confirmDelete by remember { mutableStateOf(false) }

    Choice("${m.label} · ${fmtBytes(m.bytes)}", selected, m.note, onClick = onSelect)
    Column(Modifier.padding(start = 48.dp)) {
        when {
            running -> {
                val done = work?.progress?.getLong(Jobs.KEY_DONE, 0L) ?: 0L
                Text("받는 중 ${if (m.bytes > 0) done * 100 / m.bytes else 0}%", style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.accent)
                Gap(6.dp)
                ProgressLine(if (done > 0) (done * 100 / m.bytes).toInt() else null)
                Gap(6.dp)
                SecondaryButton("그만 받기", { vm.cancel(m) })
            }
            ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("받아 뒀어요", style = MaterialTheme.typography.bodySmall, color = bd.ok, modifier = Modifier.weight(1f))
                QuietButton("지우기", { confirmDelete = true }, danger = true)
            }
            else -> {
                work?.takeIf { it.state == WorkInfo.State.FAILED }?.outputData?.getString(Jobs.KEY_ERROR)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = bd.rec)
                    Gap(4.dp)
                }
                SecondaryButton("받기", { vm.download(m) })
            }
        }
    }
    if (confirmDelete) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text("${m.label} 모델(${fmtBytes(m.bytes)})을 지울까요? 휴대폰 안에서 받아 적으려면 다시 받아야 해요.") },
            confirmButton = {
                QuietButton("지우기", {
                    confirmDelete = false
                    m.file(context).delete()
                    deletedTick++
                    onDeleted()
                }, danger = true)
            },
            dismissButton = { QuietButton("그만두기", { confirmDelete = false }) },
            containerColor = bd.elev,
        )
    }
}

@Composable
private fun KeyRow(name: String, present: Boolean, onSave: (String?) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyMedium)
                Text(if (present) "넣어 뒀어요" else "없어요", style = MaterialTheme.typography.bodySmall, color = if (present) bd.ok else bd.muted)
            }
            if (!editing) {
                QuietButton(if (present) "바꾸기" else "넣기", { editing = true; text = "" })
                if (present) QuietButton("지우기", { onSave(null) }, danger = true)
            }
        }
        if (editing) {
            Gap(6.dp)
            OutlinedTextField(
                value = text, onValueChange = { text = it.trim() },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                placeholder = { Text("$name API 키", color = bd.muted) },
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = bd.accent, unfocusedBorderColor = bd.lineStrong,
                    focusedContainerColor = bd.sunken, unfocusedContainerColor = bd.sunken,
                ),
            )
            Row {
                QuietButton("저장", { onSave(text); editing = false; text = "" }, enabled = text.isNotBlank())
                QuietButton("그만두기", { editing = false; text = "" })
            }
        }
    }
}
