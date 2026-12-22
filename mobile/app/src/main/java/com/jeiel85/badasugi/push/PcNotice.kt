package com.jeiel85.badasugi.push

import com.jeiel85.badasugi.link.PcJson
import org.json.JSONException
import org.json.JSONObject

/**
 * PC 가 보낸 알림 하나 (src-tauri/src/push.rs `Notice` 를 푼 것).
 * [kind]: rec_started · rec_stopped · meeting · phone_done · phone_failed · test — 모르는 종류는 보통 알림으로 보인다.
 */
data class PcNotice(
    val id: String,
    val pcId: String,
    val pcName: String,
    val kind: String,
    val title: String,
    val body: String,
    /** 일이 일어난 때 (유닉스 밀리초) */
    val ts: Long,
    /** 이 PC 의 지금 주소 (v0.9.8 PC 부터) */
    val hosts: List<String> = emptyList(),
    /** PC 가 보낸 알림의 순번 — PC 시계가 뒤로 가도 늘 커진다 (v0.9.8 PC 부터, 없으면 0) */
    val seq: Long = 0L,
) {
    /** 이미 보인 녹음 알림(순번 [lastSeq] · 때 [lastTs])보다 오래된 알림인지 — 순번이 없는 예전 PC 는 때로 견준다 */
    fun isOlderThan(lastSeq: Long, lastTs: Long): Boolean =
        if (seq > 0 && lastSeq > 0) seq < lastSeq else isStale(lastTs, ts)

    /** 방금 보낸 알림인지 — 중계 서버에 하루까지 묵을 수 있어, 묵은 알림의 이름 · 주소로 새것을 덮지 않게 */
    fun isFresh(nowMs: Long): Boolean = ts > 0 && kotlin.math.abs(nowMs - ts) < 10 * 60_000L

    companion object {
        const val REC_STARTED = "rec_started"
        const val REC_STOPPED = "rec_stopped"
        const val MEETING = "meeting"
        const val PHONE_DONE = "phone_done"
        const val PHONE_FAILED = "phone_failed"

        /** 이미 보인 녹음 알림(그때 [last])보다 오래된 알림인지 — 때를 모르면(0) 오래되지 않은 것으로 */
        fun isStale(last: Long, ts: Long): Boolean = ts in 1 until last

        /** 읽지 못하면 [JSONException] — 판(v)이 1 이 아니거나, PC 번호 · 제목이 없으면 */
        fun parse(json: String): PcNotice {
            val o = JSONObject(json)
            if (o.optInt("v", 0) != 1) throw JSONException("unknown version")
            val pcId = o.optString("pcId")
            val title = o.optString("title")
            if (pcId.isEmpty() || title.isEmpty()) throw JSONException("missing pcId or title")
            return PcNotice(
                id = o.optString("id"),
                pcId = pcId,
                pcName = o.optString("pcName"),
                kind = o.optString("kind"),
                title = title.take(80),
                body = o.optString("body").take(700),
                ts = o.optLong("ts", 0L),
                hosts = PcJson.strings(o.optJSONArray("hosts")),
                seq = o.optLong("seq", 0L),
            )
        }
    }
}
