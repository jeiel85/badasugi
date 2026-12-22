package com.jeiel85.badasugi.ui.send

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.link.PcTemplate
import com.jeiel85.badasugi.link.PcTemplates
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.PrimaryButton
import com.jeiel85.badasugi.ui.ProgressLine
import com.jeiel85.badasugi.ui.SectionLabel
import com.jeiel85.badasugi.ui.theme.bd
import org.json.JSONException
import java.io.IOException

/** 고른 PC 의 녹음 종류 목록을 불러온 결과 */
private sealed interface Kinds {
    data object Loading : Kinds
    /** `t` 가 null = 종류를 고를 수 없는 예전 PC. `offline` = PC 에 닿지 않아 전에 받아 둔 목록 */
    data class Loaded(val t: PcTemplates?, val offline: Boolean = false) : Kinds
    data class Failed(val message: String) : Kinds
}

/** 처음 고를 녹음 종류: 지난번 고른 것이 이 PC 에 있으면 그것, 아니면 PC 의 기본 틀 */
internal fun initialKind(list: List<PcTemplate>, last: String?, pcDefault: String?): String? =
    last?.takeIf { l -> list.any { it.id == l } } ?: pcDefault ?: list.firstOrNull()?.id

/**
 * PC 로 보내기 — 어느 PC 로(여러 대면), 요약도 할지, 어떤 녹음인지(회의 · 대화 · 교회 소그룹 …).
 * 녹음 종류는 그 PC 의 요약 틀이다. 고른 종류는 다음에 먼저 고른다.
 * PC 는 종류에 정해 둔 PC 를 먼저 고르고, 종류를 바꾸면 따라 바꾼다 (PC 를 직접 골랐으면 그대로)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SendToPcSheet(c: AppContainer, recordingId: String, onDismiss: () -> Unit) {
    val links by c.pc.links.collectAsState()
    val settings by c.settings.flow.collectAsState()
    var pcId by rememberSaveable { mutableStateOf(c.pc.pcFor(settings.lastTemplate)?.pcId) }
    var pcTouched by rememberSaveable { mutableStateOf(false) }
    var summarize by rememberSaveable { mutableStateOf(settings.pcSummarize) }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var kindTouched by rememberSaveable { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val link = links.firstOrNull { it.pcId == pcId } ?: links.firstOrNull()
    val kinds by produceState<Kinds>(Kinds.Loading, link?.pcId) {
        // 전에 받아 둔 목록을 바로 보이고, 뒤에서 새로 받아 바뀌었으면 갈아 끼운다
        val saved = link?.let { c.pc.savedKinds(it.pcId) }
        value = saved?.let { Kinds.Loaded(it) } ?: Kinds.Loading
        val l = link ?: return@produceState
        value = try {
            Kinds.Loaded(c.clientFor(l).templates().also { c.pc.rememberKinds(l.pcId, it) })
        } catch (e: IOException) {
            saved?.let { Kinds.Loaded(it, offline = true) } ?: Kinds.Failed(e.message ?: "PC 에 닿지 않아요")
        } catch (e: JSONException) {
            saved?.let { Kinds.Loaded(it) } ?: Kinds.Failed("PC 의 녹음 종류를 읽지 못했어요")
        }
    }
    val list = (kinds as? Kinds.Loaded)?.t?.list.orEmpty()
    // 목록이 오면 처음 고를 종류를 정한다 (사람이 이미 골랐으면 그대로)
    LaunchedEffect(kinds) {
        val t = (kinds as? Kinds.Loaded)?.t ?: return@LaunchedEffect
        if (!kindTouched || t.list.none { it.id == kind }) kind = initialKind(t.list, settings.lastTemplate, t.default)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = bd.elev, contentColor = bd.text) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp),
        ) {
            Text("PC 로 보내기", style = MaterialTheme.typography.titleMedium)
            Gap(4.dp)
            Text("PC 가 받아 적고, 요약까지 해서 돌려줘요.", style = MaterialTheme.typography.bodySmall, color = bd.muted)
            Gap(16.dp)

            if (links.size > 1) {
                SectionLabel("보낼 PC")
                links.forEach { l ->
                    Row(
                        Modifier.fillMaxWidth().clickable { pcId = l.pcId; pcTouched = true }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = l.pcId == link?.pcId, onClick = { pcId = l.pcId; pcTouched = true },
                            colors = RadioButtonDefaults.colors(selectedColor = bd.accent, unselectedColor = bd.muted))
                        Text(l.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
                Gap(12.dp)
            } else if (link != null) {
                Text("보낼 PC · ${link.label}", style = MaterialTheme.typography.bodySmall, color = bd.text2)
                Gap(12.dp)
            }

            Row(Modifier.fillMaxWidth().clickable { summarize = !summarize }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("요약도 해 달라고 해요", style = MaterialTheme.typography.bodyMedium)
                    Text("받아 적은 뒤 PC 의 AI 로 요약하고 제목을 붙여요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
                }
                Switch(
                    checked = summarize, onCheckedChange = { summarize = it },
                    colors = SwitchDefaults.colors(checkedTrackColor = bd.accent, uncheckedTrackColor = bd.sunken,
                        uncheckedBorderColor = bd.lineStrong, uncheckedThumbColor = bd.muted),
                )
            }

            if (summarize) {
                Gap(16.dp)
                SectionLabel("어떤 녹음인가요?")
                when (val k = kinds) {
                    Kinds.Loading -> ProgressLine(null)
                    is Kinds.Failed -> Text(
                        "${k.message}\n보내면 ${settings.lastTemplateName?.let { "지난번 고른 '$it'" } ?: "PC 의 기본 종류"}(으)로 요약해요.",
                        style = MaterialTheme.typography.bodySmall, color = bd.muted,
                    )
                    is Kinds.Loaded -> if (k.t == null) {
                        Text("이 PC 의 받아쓰기는 녹음 종류를 고를 수 없는 버전이에요 — PC 의 기본 종류로 요약해요. PC 앱을 업데이트하면 고를 수 있어요.",
                            style = MaterialTheme.typography.bodySmall, color = bd.muted)
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            k.t.list.forEach { t ->
                                FilterChip(
                                    selected = kind == t.id,
                                    onClick = {
                                        kind = t.id; kindTouched = true
                                        // 이 종류에 정해 둔 PC, 없으면 기본 PC 로 (PC 를 직접 골랐으면 그대로)
                                        if (!pcTouched) c.pc.pcFor(t.id)?.let { pcId = it.pcId }
                                    },
                                    label = { Text(t.name) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = bd.surface, labelColor = bd.text2,
                                        selectedContainerColor = bd.accentSoft, selectedLabelColor = bd.accent,
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true, selected = kind == t.id,
                                        borderColor = bd.lineStrong, selectedBorderColor = bd.accent,
                                    ),
                                )
                            }
                        }
                        list.firstOrNull { it.id == kind }?.desc?.takeIf { it.isNotBlank() }?.let {
                            Gap(2.dp)
                            Text(it, style = MaterialTheme.typography.bodySmall, color = bd.muted)
                        }
                        if (k.offline) {
                            Gap(4.dp)
                            Text("지금 PC 에 닿지 않아 전에 받아 둔 종류를 보여요.", style = MaterialTheme.typography.bodySmall, color = bd.muted)
                        }
                    }
                }
            }

            Gap(24.dp)
            val ready = link != null && (kinds !is Kinds.Loading || !summarize)
            PrimaryButton("보내기", {
                val l = link ?: return@PrimaryButton
                val chosen = list.firstOrNull { it.id == kind }
                // 종류를 불러오지 못했으면 지난번 고른 종류로 (PC 에 없으면 PC 가 기본 틀로 간다)
                val (tid, tname) = when {
                    chosen != null -> chosen.id to chosen.name
                    kinds is Kinds.Failed -> settings.lastTemplate to settings.lastTemplateName
                    else -> null to null
                }
                c.sendToPc(recordingId, l.pcId, summarize, tid, tname)
                onDismiss()
            }, modifier = Modifier.fillMaxWidth(), enabled = ready)
        }
    }
}
