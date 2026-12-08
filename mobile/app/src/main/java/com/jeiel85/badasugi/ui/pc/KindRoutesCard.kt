package com.jeiel85.badasugi.ui.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.link.KindRoutes
import com.jeiel85.badasugi.link.MAX_ALIAS
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.link.PcTemplate
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.QuietButton
import com.jeiel85.badasugi.ui.SectionLabel
import com.jeiel85.badasugi.ui.theme.bd

/**
 * 녹음 종류마다 보낼 PC — PC 가 두 대 이상일 때만 보인다.
 * 정하지 않은 종류는 맨 아래 기본 PC 로 간다.
 */
@Composable
internal fun KindRoutesCard(
    links: List<PcLink>,
    kinds: List<PcTemplate>,
    kindsByPc: Map<String, List<PcTemplate>>,
    routes: Map<String, String>,
    fallback: PcLink?,
    onRoute: (kind: String, pcId: String?) -> Unit,
    onFallback: (pcId: String) -> Unit,
) {
    SectionLabel("녹음 종류별로 보낼 PC")
    BdCard(Modifier.fillMaxWidth()) {
        Text(
            "PC 로 저절로 보낼 때, 녹음 화면에서 고른 종류에 맞춰 이 PC 로 보내요. 보내기 창에서도 이 PC 를 먼저 골라 둬요.",
            style = MaterialTheme.typography.bodySmall, color = bd.text2,
        )
        Gap(8.dp)
        if (kinds.isEmpty()) {
            Text(
                "PC 에 닿으면 그 PC 의 녹음 종류(요약 틀)가 여기 보여요. PC 받아쓰기가 v0.6.0 이상이어야 해요.",
                style = MaterialTheme.typography.bodySmall, color = bd.muted,
            )
            Gap(4.dp)
        }
        kinds.forEach { k ->
            val routed = links.firstOrNull { it.pcId == routes[k.id] }
            RouteRow(
                name = k.name,
                current = routed?.label ?: "기본 PC 로",
                set = routed != null,
                options = KindRoutes.pcsFor(k.id, links.map { it.pcId }, kindsByPc)
                    .mapNotNull { id -> links.firstOrNull { it.pcId == id }?.let { id to it.label } } + (null to "기본 PC 로 (${fallback?.label ?: "첫 PC"})"),
                onPick = { onRoute(k.id, it) },
            )
        }
        if (kinds.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 6.dp), color = bd.line)
        RouteRow(
            name = "기본 PC",
            note = "종류를 정하지 않은 녹음",
            current = fallback?.label ?: "",
            set = true,
            options = links.map { it.pcId to it.label },
            onPick = { id -> id?.let(onFallback) },
        )
    }
}

/** 종류 이름 + 고른 PC (누르면 PC 목록) */
@Composable
private fun RouteRow(
    name: String, current: String, set: Boolean,
    options: List<Pair<String?, String>>, onPick: (String?) -> Unit, note: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = bd.muted) }
        }
        Box {
            Text(
                "$current ▾",
                style = MaterialTheme.typography.bodyMedium,
                color = if (set) bd.accent else bd.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 200.dp).clip(RoundedCornerShape(8.dp))
                    .clickable { open = true }.padding(horizontal = 8.dp, vertical = 10.dp),
            )
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.background(bd.elev)) {
                options.forEach { (id, label) ->
                    DropdownMenuItem(
                        text = { Text(label, color = if (id == null) bd.text2 else bd.text) },
                        onClick = { open = false; onPick(id) },
                    )
                }
            }
        }
    }
}

/**
 * PC 이름 바꾸기 — 이름을 함께 쓰는 PC 면 PC 의 이름을 바꾸고(비우면 컴퓨터 이름으로),
 * 예전 PC 면 이 휴대폰에서만 쓰는 별명(비우면 PC 가 알려 준 이름으로)
 */
@Composable
internal fun RenameDialog(l: PcLink, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val shared = l.sharesNames
    var text by remember {
        mutableStateOf(l.alias ?: if (shared && l.pcName != l.hostName) l.pcName else "")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (shared) "PC 이름" else "PC 별명") },
        text = {
            Column {
                Text(
                    if (shared) "PC 와 그 PC 에 연결한 휴대폰 모두에 이 이름으로 보여요. 비우면 컴퓨터 이름(${l.hostName.ifEmpty { "내 PC" }})으로 돌아가요."
                    else "이 휴대폰에서만 이 이름으로 보여요 (PC 받아쓰기를 업데이트하면 PC 와 함께 써요). 비우면 PC 이름(${l.pcName.ifEmpty { "내 PC" }})으로 돌아가요.",
                    style = MaterialTheme.typography.bodySmall, color = bd.text2,
                )
                Gap(10.dp)
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(MAX_ALIAS) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("예: 집 PC · 회사 PC", color = bd.muted) },
                    shape = RoundedCornerShape(9.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = bd.accent, unfocusedBorderColor = bd.lineStrong,
                        focusedContainerColor = bd.sunken, unfocusedContainerColor = bd.sunken,
                    ),
                )
            }
        },
        confirmButton = { QuietButton("저장", { onSave(text) }) },
        dismissButton = { QuietButton("그만두기", onDismiss) },
        containerColor = bd.elev,
    )
}
