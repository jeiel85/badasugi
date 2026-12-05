package com.jeiel85.badasugi.data

import org.json.JSONArray
import org.json.JSONObject

/** 받아 적은 한 줄. 휴대폰에서 받아 적으면 화자가 없다(null) */
data class TranscriptLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: String? = null,
    val speakerNo: Int? = null,
)

/** 한 녹음의 받아 적은 결과 — 휴대폰에서 했든 PC 에서 가져왔든 같은 모양 */
data class Transcript(
    val lines: List<TranscriptLine>,
    val summary: String? = null,
    /** "phone" · "pc" */
    val source: String,
    /** 사람이 읽는 엔진 이름 ("휴대폰 · base" · "Groq" · PC 의 엔진 이름) */
    val engine: String? = null,
) {
    val plainText: String
        get() = lines.joinToString("\n") { l -> if (l.speaker.isNullOrBlank()) l.text else "${l.speaker}: ${l.text}" }

    fun toJson(): JSONObject = JSONObject().apply {
        put("source", source)
        put("engine", engine ?: JSONObject.NULL)
        put("summary", summary ?: JSONObject.NULL)
        put("lines", JSONArray().apply { lines.forEach { put(lineToJson(it)) } })
    }

    companion object {
        fun lineToJson(l: TranscriptLine): JSONObject = JSONObject().apply {
            put("startMs", l.startMs)
            put("endMs", l.endMs)
            put("text", l.text)
            put("speaker", l.speaker ?: JSONObject.NULL)
            put("speakerNo", l.speakerNo ?: JSONObject.NULL)
        }

        fun lineFromJson(o: JSONObject): TranscriptLine = TranscriptLine(
            startMs = o.optLong("startMs"),
            endMs = o.optLong("endMs"),
            text = o.optString("text"),
            speaker = o.optStringOrNull("speaker"),
            speakerNo = if (o.has("speakerNo") && !o.isNull("speakerNo")) o.optInt("speakerNo") else null,
        )

        fun fromJson(o: JSONObject): Transcript {
            val arr = o.optJSONArray("lines") ?: JSONArray()
            return Transcript(
                lines = (0 until arr.length()).map { lineFromJson(arr.getJSONObject(it)) },
                summary = o.optStringOrNull("summary"),
                source = o.optString("source", "phone"),
                engine = o.optStringOrNull("engine"),
            )
        }
    }
}

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
