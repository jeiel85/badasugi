package com.jeiel85.badasugi

import com.jeiel85.badasugi.link.NamePlan
import com.jeiel85.badasugi.link.NameSync
import com.jeiel85.badasugi.link.PcJson
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.link.PcNames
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
