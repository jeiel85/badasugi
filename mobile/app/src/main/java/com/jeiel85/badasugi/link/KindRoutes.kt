package com.jeiel85.badasugi.link

/**
 * 녹음 종류(PC 의 요약 틀)마다 보낼 PC — "교회 소그룹은 집 PC, 일반 회의는 회사 PC".
 * 정하지 않은 종류는 기본 PC(저장소의 defaultId)로 간다.
 *
 * Android 에 기대지 않는 계산만 모아 JVM 테스트로 확인한다.
 */
object KindRoutes {
    /**
     * 연결한 PC 들의 녹음 종류를 하나로 — 앞 PC 의 순서를 따르고, 뒤 PC 에만 있는 종류(내 틀)는 뒤에 붙인다.
     * 같은 id 는 한 번만 (이름은 먼저 나온 것).
     */
    fun merge(lists: List<List<PcTemplate>>): List<PcTemplate> {
        val seen = HashSet<String>()
        return lists.flatten().filter { seen.add(it.id) }
    }

    /**
     * 그 종류를 보낼 PC 번호 — 정해 둔 PC 가 아직 연결돼 있으면 그 PC, 아니면 [fallback].
     * 종류가 없으면(요약 틀을 모르는 예전 PC 등) [fallback].
     */
    fun pcFor(kind: String?, routes: Map<String, String>, linked: Collection<String>, fallback: String?): String? =
        kind?.let(routes::get)?.takeIf { it in linked } ?: fallback

    /**
     * 그 종류를 고를 수 있는 PC — 그 종류(요약 틀)가 있는 PC 와, 아직 종류를 받아 오지 못한 PC.
     * 내 틀은 만든 PC 에만 있어서, 다른 PC 로 보내면 그 PC 의 기본 틀로 요약된다.
     */
    fun pcsFor(kind: String, pcIds: List<String>, kindsByPc: Map<String, List<PcTemplate>>): List<String> =
        pcIds.filter { id -> kindsByPc[id]?.any { it.id == kind } ?: true }

    /** PC 연결을 끊으면 그 PC 로 정해 둔 종류는 기본 PC 로 돌아간다 */
    fun withoutPc(routes: Map<String, String>, pcId: String): Map<String, String> = routes.filterValues { it != pcId }
}
