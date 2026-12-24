package com.jeiel85.badasugi

import com.jeiel85.badasugi.data.Engine
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.data.Settings
import com.jeiel85.badasugi.engine.WhisperModel
import com.jeiel85.badasugi.engine.phoneEngineProblem
import com.jeiel85.badasugi.link.PcJson
import com.jeiel85.badasugi.link.PcSync
import com.jeiel85.badasugi.link.PcTemplate
import com.jeiel85.badasugi.link.UploadState
import com.jeiel85.badasugi.ui.SummaryBlock
import com.jeiel85.badasugi.ui.aiTitle
import com.jeiel85.badasugi.ui.parseSummary
import com.jeiel85.badasugi.ui.send.initialKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 2026-12-08 피드백: 녹음 종류 고르기 · 요약 제목 가져오기 · 요약 읽기 좋게 */
class FeedbackTest {
    @Test
    fun templatesFromThePc() {
        val t = PcJson.templates(
            """{"templates":[{"id":"meeting","name":"일반 회의","desc":"안건"},{"id":"small_group","name":"교회 소그룹","desc":""},{"id":"","name":"빈 것"}],"default":"meeting"}""",
        )
        assertEquals(listOf("meeting", "small_group"), t.list.map { it.id })
        assertEquals("meeting", t.default)
        // PC 가 알려 준 기본 틀이 목록에 없으면 무시
        assertNull(PcJson.templates("""{"templates":[{"id":"a","name":"A"}],"default":"gone"}""").default)
        assertEquals("a", PcJson.templates("""{"templates":[{"id":"a"}]}""").list.single().name)
    }

    @Test
    fun theKindChosenLastTimeComesFirstIfThePcHasIt() {
        val list = listOf(PcTemplate("meeting", "일반 회의", ""), PcTemplate("conversation", "대화 · 통화", ""))
        assertEquals("conversation", initialKind(list, "conversation", "meeting"))
        assertEquals("다른 PC 에 없는 종류면 그 PC 의 기본", "meeting", initialKind(list, "small_group", "meeting"))
        assertEquals("기본도 없으면 첫 종류", "meeting", initialKind(list, null, null))
        assertNull(initialKind(emptyList(), "x", null))
    }


    @Test
    fun theTitleThePcGaveIsShownWithoutTheDate() {
        assertEquals("주간 보고", aiTitle("12월 8일 오후 3:00 녹음 - 주간 보고"))
        assertNull(aiTitle("12월 8일 오전 9:05 녹음"))
        assertEquals("내가 붙인 제목", aiTitle("내가 붙인 제목"))
        assertEquals("12월 8일 오후 3:00 녹음 - 주간 보고", PcSync.titleFromPc("12월 8일 오후 3:00 녹음", " 12월 8일 오후 3:00 녹음 - 주간 보고 "))
        assertEquals("원래 제목", PcSync.titleFromPc("원래 제목", "  "))
        // PC 제목은 보낸 파일 이름("∶")으로 시작한다 — 휴대폰 제목의 ":" 로 되돌린다
        assertEquals("12월 8일 오후 3:00 녹음 - 목장 모임", PcSync.titleFromPc("12월 8일 오후 3:00 녹음", "12월 8일 오후 3∶00 녹음 - 목장 모임"))
        assertEquals("목장 모임", aiTitle("12월 8일 오후 3∶00 녹음 - 목장 모임"))
        // 새 PC 는 ":" 로 돌려준다 — 보낼 때 뺀 글자('/')도 휴대폰의 원래 제목대로
        assertEquals("A/B 3:00 - 요약", PcSync.titleFromPc("A/B 3:00", "AB 3:00 - 요약"))
        assertEquals("A/B 3:00 - 요약", PcSync.titleFromPc("A/B 3:00", "AB 3∶00 - 요약"))
    }

    /** 모델 · API 키가 없으면 녹음이 끝난 뒤에야 실패하지 않게 미리 안다 */
    @Test
    fun phoneTranscriptionNeedsAModelOrAKey() {
        val s = Settings()
        assertNull(phoneEngineProblem(s.copy(engine = Engine.LOCAL), { true }, { false }))
        assertEquals("받아 적기 모델을 먼저 받아야 해요", phoneEngineProblem(s.copy(engine = Engine.LOCAL), { false }, { true }))
        // 고른 모델만 본다
        assertEquals("받아 적기 모델을 먼저 받아야 해요",
            phoneEngineProblem(s.copy(engine = Engine.LOCAL, localModel = WhisperModel.SMALL.id), { it == WhisperModel.BASE }, { true }))
        assertNull(phoneEngineProblem(s.copy(engine = Engine.GROQ), { false }, { it == Engine.GROQ }))
        assertEquals("OpenAI API 키를 먼저 넣어야 해요", phoneEngineProblem(s.copy(engine = Engine.OPENAI), { true }, { it == Engine.GROQ }))
    }

    /** PC 에서 기록을 지우면 'PC 로 보냈어요' 에 멈추지 않고, 실패로 바뀌어 다시 보낼 수 있다 */
    @Test
    fun aRecordingDeletedOnThePcCanBeSentAgain() {
        val sent = Recording(
            id = "r1", title = "12월 8일 오후 3:00 녹음", createdAt = 1L, durationMs = 60_000,
            state = RecordingState.SENT_TO_PC, progress = 40, uploadId = "20261208-150000-abcdef", pcSessionId = "s1",
            pcId = "pc1", template = "meeting", templateName = "일반 회의",
        )
        val g = PcSync.gone(sent, PcSync.GONE_SESSION)
        assertEquals(RecordingState.FAILED, g.state)
        assertFalse("실패한 녹음은 바쁘지 않아 보내기 버튼이 보인다", g.busy)
        assertNull(g.uploadId)
        assertNull(g.pcSessionId)
        assertEquals(0, g.progress)
        assertEquals(PcSync.GONE_SESSION, g.message)
        // 다시 보낼 때 먼저 고를 PC · 녹음 종류는 그대로 둔다
        assertEquals("pc1", g.pcId)
        assertEquals("meeting", g.template)
        // 저장했다 읽어도 같다
        assertEquals(g, Recording.fromJson(g.toJson()))
    }

    /** PC 가 기다릴 필요 없다고 분명히 말하는 상태 — 모르는 상태로 읽으면 끝없이 기다린다 */
    @Test
    fun thePcSaysWhenThereIsNothingToWaitFor() {
        val jobs = PcJson.uploads("""[{"id":"a","name":"x","state":"deleted","sessionId":"s1"},{"id":"b","name":"","state":"gone"}]""")
        assertEquals(listOf(UploadState.DELETED, UploadState.GONE), jobs.map { it.state })
        assertEquals(listOf(true, true), jobs.map { it.state.finished })
    }

    @Test
    fun theKindThePcReallyUsedIsShown() {
        val sent = Recording(
            id = "r1", title = "회의", createdAt = 1L, durationMs = 60_000, state = RecordingState.SENT_TO_PC,
            uploadId = "u1", template = "my-1", templateName = "내 틀", message = PcSync.CANNOT_READ,
        )
        val used = PcJson.session("""{"id":"s1","title":"회의","template":{"id":"meeting","name":"일반 회의"},"lines":[]}""")
        val got = PcSync.fetched(sent, used)
        assertEquals("meeting" to "일반 회의", got.template to got.templateName)
        assertEquals(RecordingState.DONE, got.state)
        assertEquals("s1", got.pcSessionId)
        assertNull("읽지 못한다던 안내는 지운다", got.message)
        // 예전 PC(알려 주지 않음) · 요약하지 않은 기록(null) 이면 고른 것 그대로
        for (body in listOf("""{"id":"s1","title":"회의"}""", """{"id":"s1","title":"회의","template":null}""")) {
            assertEquals("내 틀", PcSync.fetched(sent, PcJson.session(body)).templateName)
        }
    }

    @Test
    fun summaryMarkdownBecomesBlocks() {
        val b = parseSummary(
            """
            ### 제목
            주간 보고

            ### 주요 논의
            - **예산**
              - 대상 : 12만 원 [00:46]
            1. 첫째
            - [ ] 견적 받기 [1:02:03]
            - [x] 끝낸 일


            """.trimIndent(),
        )
        assertEquals(
            listOf(
                SummaryBlock.Heading("제목"),
                SummaryBlock.Para("주간 보고"),
                SummaryBlock.Gap,
                SummaryBlock.Heading("주요 논의"),
                SummaryBlock.Item("**예산**", 0),
                SummaryBlock.Item("대상 : 12만 원 [00:46]", 1),
                SummaryBlock.Item("첫째", 0, number = "1"),
                SummaryBlock.Item("견적 받기 [1:02:03]", 0, check = false),
                SummaryBlock.Item("끝낸 일", 0, check = true),
            ),
            b,
        )
    }
}
