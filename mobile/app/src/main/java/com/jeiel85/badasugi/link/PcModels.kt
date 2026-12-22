package com.jeiel85.badasugi.link

import com.jeiel85.badasugi.data.Transcript
import com.jeiel85.badasugi.data.TranscriptLine
import com.jeiel85.badasugi.data.optStringOrNull
import org.json.JSONArray
import org.json.JSONObject

/** PC 가 받은 녹음의 처리 상태 (GET /api/v1/uploads?ids=) */
enum class UploadState {
    /** SUMMARIZING: 받아 적기는 끝났고 PC 가 요약하는 중 — 요약까지 끝나야 가져온다 */
    QUEUED, WORKING, SUMMARIZING, DONE, EMPTY, STOPPED, RETRY, FAILED,
    /** 받아 적은 기록을 PC 에서 지웠다 (v0.9.6 PC 부터) */
    DELETED,
    /** 받은 녹음이 PC 에 없고 결과도 모른다 — 기다려도 오지 않는다 (v0.9.6 PC 부터) */
    GONE,
    UNKNOWN;

    /** 더 기다릴 필요가 없는 상태 */
    val finished: Boolean get() = this == DONE || this == EMPTY || this == STOPPED || this == FAILED || this == DELETED || this == GONE

    companion object {
        fun parse(raw: String?): UploadState = when (raw?.trim()?.lowercase()) {
            "queued" -> QUEUED
            "working" -> WORKING
            "summarizing" -> SUMMARIZING
            "done" -> DONE
            "empty" -> EMPTY
            "stopped" -> STOPPED
            "retry" -> RETRY
            "failed" -> FAILED
            "deleted" -> DELETED
            "gone" -> GONE
            else -> UNKNOWN
        }
    }
}

data class UploadJob(
    val id: String,
    val name: String,
    val state: UploadState,
    val pct: Int?,
    val sessionId: String?,
    val at: String?,
)

data class PcInfo(
    val pcId: String,
    val pcName: String,
    val version: String,
    val recording: Boolean,
    val engineProblem: String?,
    /** 이름을 맞추는 PC(v0.8~)만 — 이 PC 의 컴퓨터 이름 · 이 PC 가 이 휴대폰을 부르는 이름 */
    val names: PcNames? = null,
    /** 이 PC 의 지금 주소 (v0.9.8 PC 부터 — 없으면 비어 있음) */
    val hosts: List<String> = emptyList(),
)

/** 이름을 맞추는 PC 가 알려 주는 두 이름 (src-tauri/src/link.rs `names_json`) */
data class PcNames(
    /** 휴대폰 · 알림에 보일 PC 이름 (별명이 없으면 컴퓨터 이름) */
    val pcName: String,
    /** 컴퓨터 이름 — PC 별명을 지우면 돌아갈 이름 */
    val pcHostName: String,
    /** 이 PC 가 이 휴대폰을 부르는 이름 (별명이 없으면 기종 이름) */
    val deviceName: String,
    /** PC 가 답한 때 (PC 시계 — 알림의 ts 와 견준다. v0.9.8 PC 부터, 없으면 0) */
    val ts: Long = 0L,
)

data class PcSessionSummary(
    val id: String,
    val title: String,
    val startedAt: String,
    val durationMs: Long,
    val count: Int,
    val speakers: Int,
    val preview: String,
)

data class PcSession(
    val id: String,
    val title: String,
    val startedAt: String,
    val durationMs: Long,
    val engine: String?,
    val summary: String?,
    val lines: List<TranscriptLine>,
    /** 실제로 요약한 틀 — 요약하지 않았거나 알려 주지 않는 예전 PC 면 null */
    val template: String? = null,
    val templateName: String? = null,
) {
    fun toTranscript(): Transcript = Transcript(lines = lines, summary = summary, source = "pc", engine = engine)
}

/** 녹음 종류 = PC 의 요약 틀 (일반 회의 · 대화 · 교회 소그룹 · 내 틀 …) */
data class PcTemplate(val id: String, val name: String, val desc: String)

data class PcTemplates(val list: List<PcTemplate>, val default: String?)

data class PairResult(
    val token: String,
    val deviceId: String,
    val pcId: String,
    val pcName: String,
    val version: String,
    val names: PcNames? = null,
)

/** PC 응답 JSON 읽기 — 화면 · 작업과 떨어뜨려 JVM 테스트로 확인한다 */
object PcJson {
    fun error(body: String?): String? =
        body?.let { runCatching { JSONObject(it).optStringOrNull("error") }.getOrNull() }

    fun uploads(body: String): List<UploadJob> {
        val arr = JSONArray(body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            UploadJob(
                id = id,
                name = o.optString("name"),
                state = UploadState.parse(o.optString("state")),
                pct = if (o.has("pct") && !o.isNull("pct")) o.optInt("pct").coerceIn(0, 100) else null,
                sessionId = o.optStringOrNull("sessionId"),
                at = o.optStringOrNull("at"),
            )
        }
    }

    fun info(body: String): PcInfo {
        val o = JSONObject(body)
        return PcInfo(
            pcId = o.optString("pcId"),
            pcName = o.optString("pcName"),
            version = o.optString("version"),
            recording = o.optBoolean("recording"),
            engineProblem = o.optStringOrNull("engineProblem"),
            names = namesOf(o),
            hosts = strings(o.optJSONArray("hosts")),
        )
    }

    fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }

    fun names(body: String): PcNames? = namesOf(JSONObject(body))

    /** `deviceName` 이 있으면 이름을 맞추는 PC — 없으면(예전 PC) null */
    private fun namesOf(o: JSONObject): PcNames? {
        if (!o.has("deviceName") || o.isNull("deviceName")) return null
        return PcNames(
            pcName = o.optString("pcName"),
            pcHostName = o.optString("pcHostName"),
            deviceName = o.optString("deviceName"),
            ts = o.optLong("ts", 0L),
        )
    }

    fun pair(body: String): PairResult {
        val o = JSONObject(body)
        val token = o.optString("token")
        require(token.isNotEmpty()) { "PC 가 연결 정보를 보내지 않았어요" }
        return PairResult(
            token = token,
            deviceId = o.optString("deviceId"),
            pcId = o.optString("pcId"),
            pcName = o.optString("pcName"),
            version = o.optString("version"),
            names = namesOf(o),
        )
    }

    fun templates(body: String): PcTemplates {
        val o = JSONObject(body)
        val arr = o.optJSONArray("templates") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull { i ->
            val t = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = t.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            PcTemplate(id = id, name = t.optString("name").ifEmpty { id }, desc = t.optString("desc"))
        }
        return PcTemplates(list, o.optStringOrNull("default")?.takeIf { d -> list.any { it.id == d } })
    }

    fun sessions(body: String): List<PcSessionSummary> {
        val arr = JSONArray(body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            PcSessionSummary(
                id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
                title = o.optString("title"),
                startedAt = o.optString("startedAt"),
                durationMs = o.optLong("durationMs"),
                count = o.optInt("count"),
                speakers = o.optInt("speakers"),
                preview = o.optString("preview"),
            )
        }
    }

    fun session(body: String): PcSession {
        val o = JSONObject(body)
        val arr = o.optJSONArray("lines") ?: JSONArray()
        val lines = (0 until arr.length()).mapNotNull { i ->
            val l = arr.optJSONObject(i) ?: return@mapNotNull null
            TranscriptLine(
                startMs = l.optLong("startMs"),
                endMs = l.optLong("endMs"),
                text = l.optString("text"),
                speaker = l.optStringOrNull("speaker"),
                speakerNo = if (l.has("speakerNo") && !l.isNull("speakerNo")) l.optInt("speakerNo") else null,
            )
        }
        val tpl = o.optJSONObject("template")?.let { t ->
            val id = t.optStringOrNull("id") ?: return@let null
            val name = t.optStringOrNull("name") ?: return@let null
            id to name
        }
        return PcSession(
            id = o.optString("id"),
            title = o.optString("title"),
            startedAt = o.optString("startedAt"),
            durationMs = o.optLong("durationMs"),
            engine = o.optStringOrNull("engine"),
            summary = o.optStringOrNull("summary"),
            lines = lines,
            template = tpl?.first,
            templateName = tpl?.second,
        )
    }
}
