package com.jeiel85.badasugi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jeiel85.badasugi.ui.theme.bd

/** 요약(PC 가 쓴 마크다운 회의록)의 한 줄 — 화면 · 테스트가 같이 쓴다 */
sealed interface SummaryBlock {
    /** "### 결정 사항" */
    data class Heading(val text: String) : SummaryBlock

    /** "- 글" · "1. 글" · "- [ ] 할 일". depth 0 이 맨 바깥 */
    data class Item(val text: String, val depth: Int, val check: Boolean? = null, val number: String? = null) : SummaryBlock

    data class Para(val text: String) : SummaryBlock

    data object Gap : SummaryBlock
}

/**
 * 요약 마크다운을 줄 단위로 나눈다. 회의록에 쓰는 만큼만 — 제목(#~###) · 글머리(- · * · 1.) · 할 일 체크([ ] · [x]) ·
 * 들여쓰기(2칸 = 한 단계). 굵게(**) · [시각] 은 [inline] 이 글 안에서 꾸민다.
 */
fun parseSummary(md: String): List<SummaryBlock> {
    val out = mutableListOf<SummaryBlock>()
    for (raw in md.replace("\r\n", "\n").split('\n')) {
        val line = raw.trimEnd()
        if (line.isBlank()) {
            if (out.isNotEmpty() && out.last() != SummaryBlock.Gap) out += SummaryBlock.Gap
            continue
        }
        val indent = line.length - line.trimStart().length
        val t = line.trim()
        val heading = Regex("^#{1,6}\\s+(.*)$").find(t)
        if (heading != null) {
            out += SummaryBlock.Heading(heading.groupValues[1].trim().trim('*').trim())
            continue
        }
        val depth = (indent / 2).coerceAtMost(3)
        val bullet = Regex("^[-*•]\\s+(.*)$").find(t)
        if (bullet != null) {
            val body = bullet.groupValues[1]
            val check = Regex("^\\[( |x|X)]\\s*(.*)$").find(body)
            out += if (check != null) SummaryBlock.Item(check.groupValues[2], depth, check = check.groupValues[1] != " ")
            else SummaryBlock.Item(body, depth)
            continue
        }
        val numbered = Regex("^(\\d{1,3})[.)]\\s+(.*)$").find(t)
        if (numbered != null) {
            out += SummaryBlock.Item(numbered.groupValues[2], depth, number = numbered.groupValues[1])
            continue
        }
        out += SummaryBlock.Para(t)
    }
    while (out.lastOrNull() == SummaryBlock.Gap) out.removeAt(out.lastIndex)
    return out
}

/** "**굵게**" 는 굵게, "[12:34]" · "[1:02:03]" 근거 시각은 흐리게 작게 */
fun inline(text: String, muted: Color): AnnotatedString = buildAnnotatedString {
    val token = Regex("\\*\\*(.+?)\\*\\*|\\[(\\d{1,2}:\\d{2}(?::\\d{2})?)]")
    var at = 0
    for (m in token.findAll(text)) {
        append(text.substring(at, m.range.first))
        val bold = m.groups[1]
        if (bold != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold.value) }
        } else {
            withStyle(SpanStyle(color = muted, fontFeatureSettings = "tnum", fontSize = 12.sp)) {
                append(m.groupValues[2])
            }
        }
        at = m.range.last + 1
    }
    append(text.substring(at))
}


/** 요약을 읽기 좋게: 섹션 제목 · 글머리 · 할 일 체크 상자 · 흐린 근거 시각 */
@Composable
fun SummaryView(md: String, modifier: Modifier = Modifier) {
    val blocks = remember(md) { parseSummary(md) }
    val muted = bd.muted
    SelectionContainer(modifier) {
        Column(Modifier.fillMaxWidth()) {
            blocks.forEachIndexed { i, b ->
                when (b) {
                    is SummaryBlock.Heading -> {
                        if (i > 0) Gap(14.dp)
                        Text(b.text, style = MaterialTheme.typography.titleSmall, color = bd.text)
                        Gap(6.dp)
                    }
                    is SummaryBlock.Item -> Row(Modifier.fillMaxWidth().padding(start = (b.depth * 16).dp, top = 3.dp, bottom = 3.dp)) {
                        Box(Modifier.width(18.dp).padding(top = 7.dp)) {
                            when {
                                b.check == true -> Box(Modifier.size(11.dp).clip(RoundedCornerShape(3.dp)).background(bd.accent))
                                b.check == false -> Box(Modifier.size(11.dp).border(1.5.dp, bd.muted, RoundedCornerShape(3.dp)))
                                b.number != null -> Text("${b.number}.", style = MaterialTheme.typography.bodySmall.merge(Tabular), color = bd.muted)
                                b.depth == 0 -> Box(Modifier.padding(start = 3.dp, top = 2.dp).size(5.dp).clip(CircleShape).background(bd.text2))
                                else -> Box(Modifier.padding(start = 3.dp, top = 2.dp).size(5.dp).border(1.dp, bd.muted, CircleShape))
                            }
                        }
                        Text(inline(b.text, muted), style = MaterialTheme.typography.bodyMedium.copy(lineHeight = MaterialTheme.typography.bodyLarge.lineHeight),
                            color = if (b.depth > 0) bd.text2 else bd.text, modifier = Modifier.weight(1f))
                    }
                    is SummaryBlock.Para -> Text(inline(b.text, muted), style = MaterialTheme.typography.bodyLarge, color = bd.text,
                        modifier = Modifier.padding(vertical = 2.dp))
                    SummaryBlock.Gap -> Gap(6.dp)
                }
            }
        }
    }
}
