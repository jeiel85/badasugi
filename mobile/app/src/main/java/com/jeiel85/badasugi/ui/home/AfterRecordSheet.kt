package com.jeiel85.badasugi.ui.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.ui.BdIcon
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.HGap
import com.jeiel85.badasugi.ui.Tabular
import com.jeiel85.badasugi.ui.fmtDuration
import com.jeiel85.badasugi.ui.fmtTime
import com.jeiel85.badasugi.ui.theme.bd

/**
 * 녹음이 끝나면 (설정이 '물어봐요'일 때): PC 로 보내기(연결했으면 먼저) · 휴대폰에서 받아 적기 · 나중에.
 * 휴대폰에서 받아 적을 준비가 안 됐으면([phoneProblem]) 까닭을 보이고 설정으로 보낸다.
 * '다음부터 묻지 않고 이대로 해요'를 켜고 고르면 설정의 '녹음이 끝나면'을 그 방법으로 바꾼다
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AfterRecordSheet(
    r: Recording, linked: Boolean, phoneProblem: String?,
    onPc: (always: Boolean) -> Unit, onPhone: (always: Boolean) -> Unit, onSetup: () -> Unit, onLater: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var always by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onLater, sheetState = sheet, containerColor = bd.elev) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
            Text("어떻게 받아 적을까요?", style = MaterialTheme.typography.titleMedium, color = bd.text)
            Gap(4.dp)
            Text(
                listOfNotNull(
                    "${fmtTime(r.createdAt)} 녹음", fmtDuration(r.durationMs),
                    r.marks.size.takeIf { it > 0 }?.let { "중요 표시 ${it}곳" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted,
            )
            Gap(16.dp)
            if (linked) {
                Choice(
                    R.drawable.ic_monitor, "PC 로 보내기", "PC 가 받아 적고 요약 · 제목까지 붙여요",
                    primary = true, onClick = { onPc(always) },
                )
                Gap(10.dp)
            }
            Choice(
                R.drawable.ic_phone, "휴대폰에서 받아 적기", phoneProblem?.let { "$it — 눌러서 설정 열기" } ?: "PC 없이 바로 · 요약은 없어요",
                primary = !linked, onClick = { if (phoneProblem == null) onPhone(always) else onSetup() },
            )
            if (!linked) {
                Gap(8.dp)
                Text(
                    "설정 → PC 연결에서 PC 를 연결하면 PC 로 보내 요약까지 받을 수 있어요.",
                    style = MaterialTheme.typography.bodySmall, color = bd.muted,
                )
            }
            Gap(6.dp)
            Text(
                "나중에 할게요",
                style = MaterialTheme.typography.bodyMedium, color = bd.text2,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onLater).padding(vertical = 14.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            HorizontalDivider(color = bd.line)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { always = !always },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = always, onCheckedChange = { always = it },
                    colors = CheckboxDefaults.colors(checkedColor = bd.accent, uncheckedColor = bd.muted),
                )
                Text("다음부터 묻지 않고 이대로 해요", style = MaterialTheme.typography.bodyMedium, color = bd.text2)
            }
        }
    }
}

@Composable
private fun Choice(@DrawableRes icon: Int, title: String, note: String, primary: Boolean, onClick: () -> Unit) {
    val onAccent = MaterialTheme.colorScheme.onPrimary
    val fg = if (primary) onAccent else bd.text
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (primary) bd.accent else bd.surface,
        border = if (primary) null else BorderStroke(1.dp, bd.lineStrong),
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BdIcon(icon, null, tint = if (primary) onAccent else bd.text2, size = 22.dp)
            HGap(12.dp)
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, color = fg)
                Text(note, style = MaterialTheme.typography.bodySmall, color = if (primary) onAccent.copy(alpha = 0.88f) else bd.muted)
            }
        }
    }
}
