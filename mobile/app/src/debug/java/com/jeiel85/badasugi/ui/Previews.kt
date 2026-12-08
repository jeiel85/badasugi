package com.jeiel85.badasugi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.data.TranscriptLine
import com.jeiel85.badasugi.link.PcInfo
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.record.RecorderState
import com.jeiel85.badasugi.ui.detail.LineRow
import com.jeiel85.badasugi.ui.detail.Tabs
import com.jeiel85.badasugi.ui.home.RecorderCard
import com.jeiel85.badasugi.ui.home.RecordingRow
import com.jeiel85.badasugi.ui.pc.PcRow
import com.jeiel85.badasugi.ui.pc.KindRoutesCard
import com.jeiel85.badasugi.ui.home.AutoSend
import com.jeiel85.badasugi.link.PcTemplate
import com.jeiel85.badasugi.ui.pc.PcStatus
import com.jeiel85.badasugi.ui.theme.BadasugiTheme
import com.jeiel85.badasugi.ui.theme.bd

// 화면 확인용 미리보기 (debug 에만 — android preview render 로 PNG 를 뽑는다)

private val now = System.currentTimeMillis()

@Composable
private fun Screen(dark: Boolean, content: @Composable () -> Unit) = BadasugiTheme(dark = dark) {
    Column(Modifier.background(bd.bg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
private fun HomeSample() {
    RecorderCard(RecorderState.Idle, {}, AutoSend(kinds, "small_group", "교회 소그룹", "집 PC"))
    SectionLabel("오늘")
    RecordingRow(Recording("a", "12월 8일 오후 3:00 녹음 - 목장 모임 · 로마서 8장 나눔과 기도 제목", now - 3_600_000, 3_120_000,
        state = RecordingState.DONE, templateName = "교회 소그룹")) {}
    RecordingRow(Recording("b", "12월 8일 오전 10:12 녹음", now - 7_200_000, 754_000, state = RecordingState.SENT_TO_PC, progress = 42,
        templateName = "일반 회의")) {}
    SectionLabel("어제")
    RecordingRow(Recording("c", "12월 7일 오후 8:40 녹음", now - 90_000_000, 61_000, state = RecordingState.FAILED,
        message = "PC 에 닿지 않아요 — PC 가 켜져 있고 PC · 휴대폰 모두 Tailscale 이 켜져 있는지 봐 주세요")) {}
}

@Preview(name = "home-light", widthDp = 380, heightDp = 760)
@Composable
fun HomeLight() = Screen(false) { HomeSample() }

@Preview(name = "home-dark", widthDp = 380, heightDp = 760)
@Composable
fun HomeDark() = Screen(true) { HomeSample() }

private const val SAMPLE_SUMMARY = """### 한 줄 요약
로마서 8장 말씀 나눔 · 기도 제목 · 다음 모임 장소

### 말씀 · 본문
- 로마서 8:28 — 모든 것이 합력하여 선을 이룸 [02:14]

### 나눔
- **화자 1**
  - 이직 준비로 불안했지만 말씀으로 위로받음 [05:40]
- **화자 2**
  - 아이 진학 문제로 기도 부탁 [12:03]

### 기도 제목
- 화자 2 : 아이 진학 결정 [12:30]

### 결단 · 적용
- [ ] 매일 아침 로마서 8장 한 절씩 읽기 [41:02]
- [x] 지난주 감사 일기 쓰기"""

@Composable
private fun DetailSample() {
    Text("목장 모임 · 로마서 8장 나눔과 기도 제목", style = MaterialTheme.typography.titleLarge, color = bd.text)
    Text("12월 8일 (월) 오후 3:00 · 52분 · 교회 소그룹 · 집 PC 에서", style = MaterialTheme.typography.bodySmall, color = bd.muted)
    Tabs(listOf("요약", "받아 적은 글 214"), 0) {}
    SummaryView(SAMPLE_SUMMARY)
}

@Preview(name = "detail-light", widthDp = 380, heightDp = 900)
@Composable
fun DetailLight() = Screen(false) { DetailSample() }

@Preview(name = "detail-dark", widthDp = 380, heightDp = 900)
@Composable
fun DetailDark() = Screen(true) { DetailSample() }

@Preview(name = "transcript-light", widthDp = 380, heightDp = 300)
@Composable
fun TranscriptLight() = Screen(false) {
    Tabs(listOf("요약", "받아 적은 글 214"), 1) {}
    Column(Modifier.fillMaxWidth()) {
        LineRow(TranscriptLine(134_000, 140_000, "오늘은 로마서 8장 28절을 같이 읽어 볼게요.", "화자 1", 1), showSpeaker = true)
        LineRow(TranscriptLine(141_000, 150_000, "모든 것이 합력하여 선을 이룬다는 말씀이 이번 주에 많이 와닿았어요.", "화자 1", 1), showSpeaker = false)
        LineRow(TranscriptLine(151_000, 158_000, "저도 그 구절로 위로를 받았어요.", "화자 2", 2), showSpeaker = true)
    }
}

private fun link(id: String, name: String, alias: String? = null) =
    PcLink(id, name, listOf("192.168.0.2"), 47821, "ab".repeat(32), "t", "d", "0.6.0", null, alias)

private val kinds = listOf(
    PcTemplate("meeting", "일반 회의", ""), PcTemplate("conversation", "대화 · 통화", ""), PcTemplate("small_group", "교회 소그룹", ""),
)

@Preview(name = "pcs-light", widthDp = 380, heightDp = 760)
@Composable
fun PcsLight() = Screen(false) {
    SectionLabel("연결한 PC")
    BdCard(Modifier.fillMaxWidth()) {
        PcRow(link("1", "DESKTOP-5BP128L", alias = "집 PC"), PcStatus(info = PcInfo("1", "DESKTOP-5BP128L", "0.6.0", false, null)), shown = true,
            onClick = {}, onRename = {}, onUnpair = {})
        androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 10.dp), color = bd.line)
        PcRow(link("2", "회사 PC"), PcStatus(error = "PC 에 닿지 않아요 — PC 가 켜져 있고 PC · 휴대폰 모두 Tailscale 이 켜져 있는지 봐 주세요"),
            shown = false, onClick = {}, onRename = {}, onUnpair = {})
    }
    SecondaryButton("PC 하나 더 연결하기", {})
    val pcs = listOf(link("1", "DESKTOP-5BP128L", alias = "집 PC"), link("2", "회사 PC"))
    KindRoutesCard(pcs, kinds, emptyMap(), mapOf("small_group" to "1", "meeting" to "2"), pcs[1], onRoute = { _, _ -> }, onFallback = {})
}
