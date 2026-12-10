package com.jeiel85.badasugi.ui.pc

import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.ui.SummaryView
import com.jeiel85.badasugi.link.PcSession
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.HGap
import com.jeiel85.badasugi.ui.ProgressLine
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
