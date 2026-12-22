package com.jeiel85.badasugi.push

import org.json.JSONObject

/**
 * 한 PC 에 알림 구독을 맡기지 못했을 때 언제 다시 해 볼지 — 앱을 열 때마다 꺼진 PC · 예전 판 PC 에 묻지 않게.
 * [key] 는 그때 맡기려던 구독(바뀌면 바로 다시), [oldVersion] 은 알림을 모르는 판이라 거절한 PC 의 판(판이 바뀌면 바로 다시).
 */
data class PushRetry(val key: String, val fails: Int, val nextAt: Long, val oldVersion: String?) {

    /** 지금은 건너뛸지. [reached] — 방금 PC 에 닿았으면 닿지 않아 미룬 것은 기다리지 않는다 */
    fun waits(key: String, pcVersion: String, nowMs: Long, reached: Boolean): Boolean {
        // 휴대폰 시계가 뒤로 가 끝없이 기다리지 않게, 하루보다 먼 때는 믿지 않는다
        if (key != this.key || nextAt - nowMs !in 1..DAY_MS) return false
        return if (oldVersion != null) oldVersion == pcVersion else !reached
    }

    fun toJson(): String = JSONObject().put("key", key).put("fails", fails).put("nextAt", nextAt)
        .apply { oldVersion?.let { put("oldVersion", it) } }.toString()

    companion object {
        internal const val DAY_MS = 24 * 3600_000L
        private val STEPS_MS = longArrayOf(60_000L, 5 * 60_000L, 30 * 60_000L)

        /** 닿지 않았거나 PC 가 거절함 — 1분 · 5분 · 30분 뒤 */
        fun failed(prev: PushRetry?, key: String, nowMs: Long): PushRetry {
            val fails = (prev?.takeIf { it.key == key && it.oldVersion == null }?.fails ?: 0) + 1
            return PushRetry(key, fails, nowMs + STEPS_MS[(fails - 1).coerceAtMost(STEPS_MS.size - 1)], null)
        }

        /** 알림을 모르는 예전 판 PC — 판이 바뀔 때까지, 판이 바뀐 것을 모를 수 있으니 길어도 하루 */
        fun oldPc(key: String, pcVersion: String, nowMs: Long) = PushRetry(key, 0, nowMs + DAY_MS, pcVersion)

        fun fromJson(s: String?): PushRetry? = runCatching {
            val o = JSONObject(s ?: return null)
            PushRetry(o.getString("key"), o.getInt("fails"), o.getLong("nextAt"), if (o.has("oldVersion")) o.getString("oldVersion") else null)
        }.getOrNull()
    }
}
