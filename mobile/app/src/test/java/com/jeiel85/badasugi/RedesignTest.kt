package com.jeiel85.badasugi

import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.record.RecorderController
import com.jeiel85.badasugi.record.RecorderService
import com.jeiel85.badasugi.record.RecorderState
import com.jeiel85.badasugi.ui.detail.speedLabel
import com.jeiel85.badasugi.ui.home.Filter
import com.jeiel85.badasugi.ui.home.RowText
import com.jeiel85.badasugi.ui.home.autoSendFor
import com.jeiel85.badasugi.ui.home.matches
import com.jeiel85.badasugi.ui.home.matchesQuery
import com.jeiel85.badasugi.ui.home.previewOf
import com.jeiel85.badasugi.ui.home.sentTo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-08 휴대폰 화면 개편: 탭 없는 처음 화면 · 녹음 중 화면(잠시 멈춤 · 중요 표시) · 찾기 · 거르기 */
class RedesignTest {
    private fun rec(id: String, state: RecordingState = RecordingState.DONE, uploadId: String? = null, pcId: String? = null) =
        Recording(id, "12월 8일 오후 3:00 녹음 - 주간 보고", 0, 60_000, state = state, uploadId = uploadId, pcId = pcId)

    @Test
    fun pausedTimeIsNotCounted() {
        val r = RecorderState.Recording("a", startedAtElapsed = 1_000)
        assertEquals(9_000, r.elapsed(10_000))
        // 5초에 멈췄으면 그 뒤로는 늘지 않는다
        val paused = r.copy(pausedAt = 5_000)
        assertEquals(4_000, paused.elapsed(10_000))
        assertTrue(paused.paused)
        // 3초 멈췄다가 이었으면 그만큼 빠진다
        val resumed = r.copy(pausedTotal = 3_000)
        assertEquals(6_000, resumed.elapsed(10_000))
        assertFalse(resumed.paused)
    }

    @Test
    fun marksAreKeptOncePerSpot() {
        val c = RecorderController()
        c.mark(5_000) // 녹음 중이 아니면 아무것도 하지 않는다
        c.set(RecorderState.Recording("a", startedAtElapsed = 0))
        c.mark(5_000)
        c.mark(6_000) // 2초 안에 또 누르면 한 번
        c.mark(12_000)
        assertEquals(listOf(5_000L, 12_000L), (c.state.value as RecorderState.Recording).marks)
        // 멈춘 동안에 누르면 멈춘 자리에
        c.set((c.state.value as RecorderState.Recording).copy(pausedAt = 20_000))
        c.mark(30_000)
        assertEquals(20_000L, (c.state.value as RecorderState.Recording).marks.last())
    }

    @Test
    fun soundLevelIsScaledForTheWaveform() {
        assertEquals(0f, RecorderService.levelOf(0), 0f)
        assertEquals(1f, RecorderService.levelOf(32_767), 0.001f)
        val quiet = RecorderService.levelOf(300)
        val loud = RecorderService.levelOf(10_000)
        assertTrue(quiet > 0f && quiet < loud && loud < 1f)
    }

    @Test
    fun marksSurviveSaving() {
        val r = rec("a").copy(marks = listOf(1_000, 65_000))
        assertEquals(r, Recording.fromJson(r.toJson()))
        // 예전 녹음(marks 없음)도 읽힌다
        val old = r.toJson().apply { remove("marks") }
        assertEquals(emptyList<Long>(), Recording.fromJson(JSONObject(old.toString())).marks)
    }

    @Test
    fun previewSkipsHeadingsBulletsAndTimes() {
        val summary = """### 한 줄 요약
- **배포**는 다음 주 금요일로 [03:12]

### 할 일
- [ ] 테스트 서버 점검"""
        assertEquals("배포는 다음 주 금요일로", previewOf(summary, listOf("첫 줄")))
        assertEquals("만 있는 체크", previewOf("1. [x] 만 있는 체크", emptyList()))
        // 요약이 없거나 제목뿐이면 받아 적은 첫 줄
        assertEquals("안녕하세요", previewOf(null, listOf("  ", "안녕하세요")))
        assertEquals("안녕하세요", previewOf("### 제목만", listOf("안녕하세요")))
        assertNull(previewOf(null, emptyList()))
    }

    @Test
    fun filtersByWhereItWasTranscribed() {
        val phone = rec("p")
        val sent = rec("s", uploadId = "u1", pcId = "home")
        val sending = rec("g", state = RecordingState.SENDING, pcId = "work")
        val legacy = rec("l", state = RecordingState.SENT_TO_PC) // v0.5: PC 번호 없음 = 먼저 고를 PC
        val failedBeforeSending = rec("f", state = RecordingState.FAILED, pcId = "home")
        assertNull(sentTo(phone, "home"))
        assertEquals("home", sentTo(sent, "work"))
        assertEquals("work", sentTo(sending, "home"))
        assertEquals("work", sentTo(legacy, "work"))
        // PC 에서 지워 uploadId 를 비운 녹음은 다시 '이 휴대폰' 것
        assertNull(sentTo(failedBeforeSending, "home"))

        val all = listOf(phone, sent, sending, legacy, failedBeforeSending)
        assertEquals(all, all.filter { matches(it, Filter.ALL, "home") })
        assertEquals(listOf(phone, failedBeforeSending), all.filter { matches(it, Filter.PHONE, "home") })
        assertEquals(listOf(sent, legacy), all.filter { matches(it, Filter.pc("home"), "home") })
        assertEquals(listOf(sending), all.filter { matches(it, Filter.pc("work"), "home") })
    }

    @Test
    fun searchLooksAtTitleKindAndText() {
        val r = rec("a").copy(templateName = "교회 소그룹")
        val text = RowText("미리보기", "로마서 8장 나눔\n기도 제목")
        assertTrue(matchesQuery(r, null, ""))
        assertTrue(matchesQuery(r, null, "주간"))
        assertTrue(matchesQuery(r, null, "소그룹"))
        assertTrue(matchesQuery(r, text, " 로마서 "))
        assertFalse(matchesQuery(r, text, "예산"))
        assertFalse(matchesQuery(r, null, "로마서"))
    }

    @Test
    fun autoSendShowsOnlyWhenSendingToAPcByItself() {
        val links = listOf(link("home", "집 PC"), link("work", "회사 PC"))
        assertNull(autoSendFor(AfterRecord.ASK, links, emptyList(), null, null, emptyMap(), "home"))
        assertNull(autoSendFor(AfterRecord.PC, emptyList(), emptyList(), null, null, emptyMap(), null))
        assertEquals("집 PC", autoSendFor(AfterRecord.PC, links, emptyList(), null, null, emptyMap(), "home")?.pcLabel)
        // 종류에 정해 둔 PC 로
        assertEquals("회사 PC", autoSendFor(AfterRecord.PC, links, emptyList(), "meeting", "일반 회의", mapOf("meeting" to "work"), "home")?.pcLabel)
    }

    @Test
    fun speedLabels() {
        assertEquals(listOf("1.0×", "1.25×", "1.5×", "2.0×", "0.75×"), listOf(1f, 1.25f, 1.5f, 2f, 0.75f).map(::speedLabel))
    }

    private fun link(id: String, name: String) = PcLink(id, name, listOf("100.64.0.2"), 47821, "ab".repeat(32), "t", "d", "0.7.3", null, null)
}
