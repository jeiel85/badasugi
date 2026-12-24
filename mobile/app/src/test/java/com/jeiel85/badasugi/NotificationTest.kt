package com.jeiel85.badasugi

import com.jeiel85.badasugi.record.RecorderController
import com.jeiel85.badasugi.record.RecorderService
import com.jeiel85.badasugi.record.RecorderState
import com.jeiel85.badasugi.work.Notifications
import com.jeiel85.badasugi.work.Notifications.NowBarRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 녹음 알림: 제목 · 본문 · 단추, 끝난 뒤 늦게 닿은 단추, Now Bar 로 올리는 길 */
class NotificationTest {
    @Test
    fun recordingText() {
        val t = RecorderService.notificationText(paused = false, elapsedMs = 65_000, name = "12월 10일 오후 2:00 녹음", marks = 0)
        assertEquals("녹음 중", t.title)
        // 녹음 중에는 시간이 머리글의 흐르는 시계에 있어 본문에 넣지 않는다
        assertEquals("12월 10일 오후 2:00 녹음", t.detail)
    }

    @Test
    fun pausedTextShowsWhereItStoppedAndMarks() {
        val t = RecorderService.notificationText(paused = true, elapsedMs = 65_000, name = "12월 10일 오후 2:00 녹음", marks = 2)
        assertEquals("일시정지됨", t.title)
        assertEquals("01:05에서 멈춤 · 12월 10일 오후 2:00 녹음 · 중요 표시 2곳", t.detail)
    }

    @Test
    fun buttonsSwapPauseAndResume() {
        val recording = RecorderService.notificationButtons(paused = false)
        assertEquals(listOf("중요 표시", "일시정지", "끝내기"), recording.map { it.label })
        assertEquals(
            listOf(RecorderService.ACTION_MARK, RecorderService.ACTION_PAUSE, RecorderService.ACTION_STOP),
            recording.map { it.action },
        )
        val paused = RecorderService.notificationButtons(paused = true)
        assertEquals(listOf("중요 표시", "이어서", "끝내기"), paused.map { it.label })
        assertEquals(RecorderService.ACTION_RESUME, paused[1].action)
        // 일시정지 · 이어서는 같은 자리(PendingIntent) — 단추마다 requestCode 가 겹치지 않는다
        assertEquals(recording[1].requestCode, paused[1].requestCode)
        assertEquals(3, recording.map { it.requestCode }.toSet().size)
    }

    @Test
    fun lateMarkAfterStopDoesNothing() {
        val c = RecorderController()
        c.set(RecorderState.Recording("a", startedAtElapsed = 0))
        c.mark(5_000)
        c.set(RecorderState.Idle) // 녹음을 끝냄
        c.mark(9_000) // 알림에 남아 있던 '중요 표시'가 늦게 닿음
        assertEquals(RecorderState.Idle, c.state.value)
        c.update { it.copy(pausedAt = 9_000) } // 늦게 닿은 '일시정지'도 마찬가지
        assertFalse(c.state.value is RecorderState.Recording)
    }

    @Test
    fun nowBarRoute() {
        // Android 16 전에는 승격 요청이 없다 — 옵션도 읽지 않는다
        assertEquals(NowBarRoute.NONE, Notifications.nowBarRoute(35, "samsung") { error("읽으면 안 됨") })
        // 갤럭시가 아니면 Live Update 요청만 — 옵션을 읽지 않는다
        assertEquals(NowBarRoute.STANDARD, Notifications.nowBarRoute(36, "Google") { error("읽으면 안 됨") })
        assertEquals(NowBarRoute.STANDARD, Notifications.nowBarRoute(36, null) { error("읽으면 안 됨") })
        // 갤럭시 + '모든 앱의 실시간 알림' 켜짐 → 받아쓰기 이름 그대로
        assertEquals(NowBarRoute.STANDARD, Notifications.nowBarRoute(36, "samsung") { true })
        assertEquals(NowBarRoute.STANDARD, Notifications.nowBarRoute(37, "SAMSUNG") { true })
        // 꺼졌거나 못 읽으면 삼성 extra 까지 (Gemini 이름이지만 Now Bar 에는 뜬다)
        assertEquals(NowBarRoute.SAMSUNG_AUTOMATION, Notifications.nowBarRoute(36, "samsung") { false })
        assertEquals(NowBarRoute.SAMSUNG_AUTOMATION, Notifications.nowBarRoute(36, "samsung") { null })
    }

    @Test
    fun notificationIsRebuiltWhenTheNowBarRouteChanges() {
        val st = RecorderState.Recording("a", startedAtElapsed = 0)
        val gemini = st to NowBarRoute.SAMSUNG_AUTOMATION
        assertFalse(RecorderService.notificationChanged(gemini, st.copy(pausedTotal = 5) to NowBarRoute.SAMSUNG_AUTOMATION))
        // 녹음 중에 '모든 앱의 실시간 알림'을 켜고 돌아옴
        assertTrue(RecorderService.notificationChanged(gemini, st to NowBarRoute.STANDARD))
        assertTrue(RecorderService.notificationChanged(gemini, st.copy(pausedAt = 9) to NowBarRoute.SAMSUNG_AUTOMATION))
        assertTrue(RecorderService.notificationChanged(gemini, st.copy(marks = listOf(1)) to NowBarRoute.SAMSUNG_AUTOMATION))
    }

    @Test
    fun promotionReportTellsWhyItWasNotPromoted() {
        fun report(allowed: Boolean, promotable: Boolean?, promoted: Boolean?) =
            Notifications.promotionReport("PC 녹음 알림", NowBarRoute.SAMSUNG_AUTOMATION, allowed, promotable, promoted)
        assertTrue(report(true, true, true).contains("승격됨"))
        assertTrue(report(false, true, false).contains("꺼져 있거나"))
        assertTrue(report(true, false, false).contains("조건에 맞지 않음"))
        assertTrue(report(true, true, false).contains("시스템이 올리지 않음"))
        assertTrue(report(true, null, null).contains("떠 있지 않음"))
        assertTrue(report(true, true, true).contains("SAMSUNG_AUTOMATION"))
        assertTrue(report(true, true, true).startsWith("PC 녹음 알림"))
    }
}
