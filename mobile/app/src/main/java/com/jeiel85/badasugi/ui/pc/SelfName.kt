package com.jeiel85.badasugi.ui.pc

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.link.MAX_ALIAS
import com.jeiel85.badasugi.link.NameSync
import com.jeiel85.badasugi.link.PcClient
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.QuietButton
import com.jeiel85.badasugi.ui.SectionLabel
import com.jeiel85.badasugi.ui.theme.bd

/** 이 휴대폰 이름 — PC 화면 · PC 알림에 이 이름으로 보인다 (이름을 함께 쓰는 PC 가 있을 때만) */
@Composable
internal fun SelfNameRow(myName: String?, onRename: () -> Unit) {
    val model = PcClient.deviceName()
    val name = NameSync.shown(myName.orEmpty(), model)
    Gap(6.dp)
    SectionLabel("이 휴대폰 이름")
    BdCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (name != model) Text(model, style = MaterialTheme.typography.bodySmall, color = bd.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("연결한 PC 에 이 이름으로 보여요 · PC 에서 바꿔도 함께 바뀌어요", style = MaterialTheme.typography.bodySmall, color = bd.text2)
            }
            QuietButton("이름 바꾸기", onRename)
        }
    }
}

@Composable
internal fun SelfNameDialog(myName: String?, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val model = PcClient.deviceName()
    var text by remember { mutableStateOf(myName.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("이 휴대폰 이름") },
        text = {
            Column {
                Text(
                    "연결한 PC 모두에 이 이름으로 보여요. 비우면 기종 이름($model)으로 돌아가요.",
                    style = MaterialTheme.typography.bodySmall, color = bd.text2,
                )
                Gap(10.dp)
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(MAX_ALIAS) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("예: 내 폰 · 업무폰", color = bd.muted) },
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
