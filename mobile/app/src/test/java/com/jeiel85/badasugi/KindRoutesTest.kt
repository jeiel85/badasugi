package com.jeiel85.badasugi

import com.jeiel85.badasugi.link.KindRoutes
import com.jeiel85.badasugi.link.MAX_ALIAS
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.link.PcTemplate
import com.jeiel85.badasugi.link.cleanAlias
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2026-12-08 피드백: 녹음 종류별로 보낼 PC · 휴대폰에서 붙이는 PC 별명 */
class KindRoutesTest {
    private val meeting = PcTemplate("meeting", "일반 회의", "")
    private val group = PcTemplate("small_group", "교회 소그룹", "")
    private val mine = PcTemplate("my-1a2b", "주간 보고", "")

    @Test
    fun kindsOfAllPcsAreMergedInOrder() {
        val merged = KindRoutes.merge(listOf(listOf(meeting, group), listOf(PcTemplate("meeting", "다른 이름", ""), mine)))
        assertEquals(listOf("meeting", "small_group", "my-1a2b"), merged.map { it.id })
        assertEquals("같은 id 는 먼저 나온 이름", "일반 회의", merged.first().name)
        assertEquals(emptyList<PcTemplate>(), KindRoutes.merge(emptyList()))
    }

    @Test
    fun aKindGoesToItsPcOrTheDefaultPc() {
        val routes = mapOf("small_group" to "home", "meeting" to "office")
        val linked = listOf("home", "office")
        assertEquals("home", KindRoutes.pcFor("small_group", routes, linked, "office"))
        assertEquals("office", KindRoutes.pcFor("meeting", routes, linked, "home"))
        assertEquals("정하지 않은 종류는 기본 PC", "home", KindRoutes.pcFor("lecture", routes, linked, "home"))
        assertEquals("종류를 모르면 기본 PC", "home", KindRoutes.pcFor(null, routes, linked, "home"))
        assertEquals("정해 둔 PC 를 끊었으면 기본 PC", "office", KindRoutes.pcFor("small_group", routes, listOf("office"), "office"))
        assertNull(KindRoutes.pcFor("meeting", emptyMap(), emptyList(), null))
    }

    @Test
    fun onlyPcsThatHaveTheKindCanBeChosen() {
        val byPc = mapOf("home" to listOf(meeting, group, mine), "office" to listOf(meeting, group))
        assertEquals(listOf("home", "office"), KindRoutes.pcsFor("meeting", listOf("home", "office"), byPc))
        assertEquals("내 틀은 만든 PC 만", listOf("home"), KindRoutes.pcsFor("my-1a2b", listOf("home", "office"), byPc))
        assertEquals("종류를 받아 오지 못한 PC 는 고를 수 있게", listOf("home", "new"), KindRoutes.pcsFor("my-1a2b", listOf("home", "office", "new"), byPc))
    }

    @Test
    fun unpairingAPcDropsItsRoutes() {
        assertEquals(mapOf("meeting" to "office"), KindRoutes.withoutPc(mapOf("small_group" to "home", "meeting" to "office"), "home"))
    }

    @Test
    fun aliasIsTrimmedAndEmptyMeansThePcName() {
        assertEquals("집 PC", cleanAlias("  집   PC ", "DESKTOP-5BP128L"))
        assertNull(cleanAlias("   ", "DESKTOP-5BP128L"))
        assertNull("PC 이름과 같으면 별명 없음", cleanAlias("DESKTOP-5BP128L", "DESKTOP-5BP128L"))
        assertEquals(MAX_ALIAS, cleanAlias("가".repeat(MAX_ALIAS + 20), "x")!!.length)
    }

    @Test
    fun theLabelIsTheAliasThenThePcName() {
        val l = PcLink("1", "DESKTOP-5BP128L", listOf("192.168.0.2"), 47821, "ab".repeat(32), "t", "d", "0.6.0", null)
        assertEquals("DESKTOP-5BP128L", l.label)
        assertEquals("집 PC", l.copy(alias = "집 PC").label)
        assertEquals("내 PC", l.copy(pcName = "").label)
    }
}
