package com.jeiel85.badasugi

import com.jeiel85.badasugi.link.HostOrder
import com.jeiel85.badasugi.link.NamePlan
import com.jeiel85.badasugi.link.NameSync
import com.jeiel85.badasugi.link.PcJson
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.link.PcNames
import com.jeiel85.badasugi.link.cleanAlias
import com.jeiel85.badasugi.link.clipAlias
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2026-12-08 요청: PC · 휴대폰 이름을 어느 쪽에서 바꿔도 양쪽에 보이게 */
class NameSyncTest {
    private val model = "samsung SM-X710"
    private fun link(alias: String? = null, selfName: String? = null) = PcLink(
        pcId = "pc1", pcName = "DESKTOP-1", hosts = listOf("100.64.0.1"), port = 47821, fingerprint = "f",
        token = "t", deviceId = "d", version = "0.8.0", lastHost = null, alias = alias, selfName = selfName,
    )
    private fun names(device: String, pc: String = "DESKTOP-1", host: String = "DESKTOP-1") = PcNames(pc, host, device)

    @Test
    fun aNameSetOnThePcBecomesThePhoneName() {
        // 처음 맞출 때 PC 에 붙여 둔 이름을 받는다
        assertEquals(NamePlan("거실 태블릿", null, null, false), NameSync.plan(link(), names("거실 태블릿"), null, model))
        // 기종 이름 그대로면 정하지 않은 채로 둔다
        assertEquals(NamePlan(null, null, null, false), NameSync.plan(link(), names(model), null, model))
        // 맞춘 뒤 PC 에서 바꾸면 받는다 — 휴대폰에서 정해 둔 이름보다 나중이다
        assertEquals("새 이름", NameSync.plan(link(selfName = "거실 태블릿"), names("새 이름"), "거실 태블릿", model).myName)
        // PC 에서 비우면 (기종 이름으로) 휴대폰도 기종 이름으로
        assertEquals("", NameSync.plan(link(selfName = "거실 태블릿"), names(model), "거실 태블릿", model).myName)
    }

    @Test
    fun thePhoneNameGoesToPcsThatCallItOtherwise() {
        // 다른 PC 에서 받은 이름 · 휴대폰에서 바꾼 이름을 아직 모르는 PC 에 보낸다
        val p = NameSync.plan(link(selfName = model), names(model), "거실 태블릿", model)
        assertEquals("거실 태블릿", p.sendDevice)
        assertEquals("거실 태블릿", p.myName)
        // 휴대폰에서 기종 이름으로 되돌렸으면 "" 를 보내 PC 의 이름을 지운다
        assertEquals("", NameSync.plan(link(selfName = "거실 태블릿"), names("거실 태블릿"), "", model).sendDevice)
        // 이미 같으면 아무것도 보내지 않는다
        assertNull(NameSync.plan(link(selfName = "거실 태블릿"), names("거실 태블릿"), "거실 태블릿", model).sendDevice)
        assertNull(NameSync.plan(link(selfName = model), names(model), "", model).sendDevice)
    }

    @Test
    fun aPcNameChangedOnThePhoneReachesThePcLater() {
        // 닿지 않을 때 바꿔 둔 이름은 다음에 보낸다
        val pending = NameSync.plan(link(alias = "집 PC", selfName = model), names(model, pc = "공부방"), null, model)
        assertEquals("집 PC", pending.sendPc)
        // PC 가 이미 그 이름이면 적어 둔 것만 지운다
        val same = NameSync.plan(link(alias = "집 PC", selfName = model), names(model, pc = "집 PC"), null, model)
        assertEquals(null to true, same.sendPc to same.dropAlias)
    }

    /** 닿지 않을 때 적어 둔 이름이 그사이 PC 에서 바꾼 더 새 이름을 덮지 않는다 */
    @Test
    fun aNewerNameOnThePcWinsOverAPendingOne() {
        val waiting = link(alias = "집 PC", selfName = model).copy(aliasBase = "DESKTOP-1")
        assertEquals("그대로면 보낸다", "집 PC", NameSync.plan(waiting, names(model), null, model).sendPc)
        val p = NameSync.plan(waiting, names(model, pc = "공부방"), null, model)
        assertEquals("PC 에서 바꿨으면 PC 를 따른다", null to true, p.sendPc to p.dropAlias)
        // 보내기 전에 그 PC 를 다시 등록했어도(이름을 맞춘 기록이 없음) 적어 둔 이름은 보낸다
        val again = link(alias = "집 PC").copy(aliasBase = "공부방")
        assertEquals("집 PC", NameSync.plan(again, names(model, pc = "공부방"), null, model).sendPc)
    }

    /** Codex 리뷰(PR #92): 순서가 바뀌어 늦게 닿은 옛 알림이 새 주소 · 이름을 덮지 않는다 */
    @Test
    fun aLateNoticeDoesNotBringBackTheOldAddress() {
        val a = "100.64.0.1"
        val b = "100.64.0.2"
        val start = link(selfName = model).copy(hosts = listOf(a), lastHost = a, pcName = "DESKTOP-1")
        val now = start.heard(2_000, "공부방", listOf(b))
        assertEquals(listOf(b, a), now.hosts)
        assertEquals("늦게 닿은 옛 알림", now, now.heard(1_000, "DESKTOP-1", listOf(a)))
        assertEquals("그다음 알림", "거실", now.heard(3_000, "거실", listOf(b)).pcName)
        assertEquals("이름을 함께 쓰지 않는 PC 는 주소만", "DESKTOP-1", link().copy(pcName = "DESKTOP-1").heard(1, "공부방", listOf(b)).pcName)
        // PC 정보를 받은 뒤에 닿은, 그보다 먼저 보낸 알림도
        assertEquals(5_000L, PcJson.names("""{"pcName":"A","pcHostName":"A","deviceName":"B","ts":5000}""")!!.ts)
    }

    @Test
    fun longNamesFromThePcAreNotCutOnThePhone() {
        val sixty = "가".repeat(60)
        assertEquals(sixty, cleanAlias("  $sixty  ", "DESKTOP-1"))
        assertEquals(sixty, cleanAlias(sixty + "나", "DESKTOP-1"))
        // PC 처럼 글자로 센다 — 그림 문자 하나는 한 글자, 반으로 자르지 않는다
        assertEquals("🏠".repeat(60), clipAlias("🏠".repeat(61)))
    }

    @Test
    fun thePcTellsItsCurrentAddresses() {
        val i = PcJson.info("""{"pcId":"a","pcName":"A","version":"0.9.8","hosts":["100.101.2.3"]}""")
        assertEquals(listOf("100.101.2.3"), i.hosts)
        assertEquals("예전 PC", emptyList<String>(), PcJson.info("""{"pcId":"a","pcName":"A"}""").hosts)
        val old = listOf("192.168.0.5", "100.70.0.1")
        // 바뀐 주소로 — 예전 Wi-Fi 주소는 빠지고, 마지막에 됐던 주소는 남는다
        assertEquals(listOf("100.101.2.3"), HostOrder.refreshed(old, i.hosts, null))
        assertEquals(listOf("100.101.2.3", "192.168.0.5"), HostOrder.refreshed(old, i.hosts, "192.168.0.5"))
        // 알려 줄 것이 없거나 Tailscale 주소가 아니면 그대로
        assertEquals(old, HostOrder.refreshed(old, emptyList(), null))
        assertEquals(old, HostOrder.refreshed(old, listOf("8.8.8.8", "100.128.0.1", "evil.example", "100.64.0"), null))
    }

    @Test
    fun anOldAliasIsUploadedOnlyWhenThePcHasNoName() {
        // 이름을 맞추기 전(v0.7) 휴대폰에만 붙인 별명 — PC 에 이름이 없으면 PC 로 올린다
        assertEquals("집 PC", NameSync.plan(link(alias = "집 PC"), names(model), null, model).sendPc)
        // PC 에 이미 이름이 있으면 PC 의 이름을 따르고 휴대폰 별명은 지운다
        val p = NameSync.plan(link(alias = "집 PC"), names(model, pc = "공부방"), null, model)
        assertEquals(null to true, p.sendPc to p.dropAlias)
    }

    @Test
    fun onlyNewPcsReportNames() {
        assertNull("예전 PC 는 deviceName 이 없다", PcJson.info("""{"pcId":"a","pcName":"DESKTOP-1","version":"0.7.2"}""").names)
        val i = PcJson.info("""{"pcId":"a","pcName":"공부방","pcHostName":"DESKTOP-1","deviceName":"거실 태블릿","version":"0.8.0"}""")
        assertEquals(PcNames("공부방", "DESKTOP-1", "거실 태블릿"), i.names)
        assertEquals(PcNames("공부방", "DESKTOP-1", "거실 태블릿"),
            PcJson.names("""{"pcName":"공부방","pcHostName":"DESKTOP-1","deviceName":"거실 태블릿"}"""))
    }
}
