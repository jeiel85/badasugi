package com.jeiel85.badasugi.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

enum class RecordingState {
    /** 녹음만 있음 */
    RECORDED,
    /** 휴대폰에서 받아 적는 중 */
    TRANSCRIBING,
    /** PC 로 보내는 중 */
    SENDING,
    /** PC 가 받았고, PC 에서 받아 적는 중 */
    SENT_TO_PC,
    /** 받아 적기 끝 */
    DONE,
    FAILED,
}

data class Recording(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationMs: Long,
    val state: RecordingState = RecordingState.RECORDED,
    /** 0~100, 진행 중일 때만 뜻이 있다 */
    val progress: Int = 0,
    /** 실패 · 안내 문구 ('~해요' 투) */
    val message: String? = null,
    /** PC 가 준 받은 녹음 번호 */
    val uploadId: String? = null,
    val pcSessionId: String? = null,
    /** 보낸(보낼) PC 의 연결 번호 — v0.5 에 보낸 것은 없다(null = 첫 PC) */
    val pcId: String? = null,
    /** PC 에 요약을 맡길 때 고른 녹음 종류(요약 틀 id · 이름). 고르지 않았으면 null = PC 의 기본 틀 */
    val template: String? = null,
    val templateName: String? = null,
    /** PC 에 요약도 맡겼는지 */
    val summarize: Boolean = true,
    /** 녹음하면서 중요 표시한 곳 — 녹음 안의 시각(ms) */
    val marks: List<Long> = emptyList(),
) {
    val busy: Boolean get() = state == RecordingState.TRANSCRIBING || state == RecordingState.SENDING || state == RecordingState.SENT_TO_PC

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("createdAt", createdAt); put("durationMs", durationMs)
        put("state", state.name); put("progress", progress)
        put("message", message ?: JSONObject.NULL)
        put("uploadId", uploadId ?: JSONObject.NULL)
        put("pcSessionId", pcSessionId ?: JSONObject.NULL)
        put("pcId", pcId ?: JSONObject.NULL)
        put("template", template ?: JSONObject.NULL)
        put("templateName", templateName ?: JSONObject.NULL)
        put("summarize", summarize)
        put("marks", org.json.JSONArray(marks))
    }

    companion object {
        fun fromJson(o: JSONObject): Recording = Recording(
            id = o.getString("id"),
            title = o.optString("title"),
            createdAt = o.optLong("createdAt"),
            durationMs = o.optLong("durationMs"),
            state = RecordingState.entries.firstOrNull { it.name == o.optString("state") } ?: RecordingState.RECORDED,
            progress = o.optInt("progress"),
            message = o.optStringOrNull("message"),
            uploadId = o.optStringOrNull("uploadId"),
            pcSessionId = o.optStringOrNull("pcSessionId"),
            pcId = o.optStringOrNull("pcId"),
            template = o.optStringOrNull("template"),
            templateName = o.optStringOrNull("templateName"),
            summarize = o.optBoolean("summarize", true),
            marks = o.optJSONArray("marks")?.let { a -> List(a.length()) { a.optLong(it) } }.orEmpty(),
        )
    }
}

/**
 * 녹음 보관함: filesDir/recordings/<id>/{meta.json, audio.m4a, transcript.json}.
 * 화면과 작업(WorkManager)이 같은 프로세스에서 이 하나를 함께 쓴다.
 */
class RecordingStore(context: Context) {
    private val root = File(context.filesDir, "recordings").apply { mkdirs() }
    private val _all = MutableStateFlow(load())
    val all: StateFlow<List<Recording>> = _all.asStateFlow()

    fun dir(id: String): File = File(root, id)
    fun audio(id: String): File = File(dir(id), AUDIO)
    private fun metaFile(id: String) = File(dir(id), "meta.json")
    private fun transcriptFile(id: String) = File(dir(id), "transcript.json")

    fun get(id: String): Recording? = _all.value.firstOrNull { it.id == id }

    /** 새 녹음 폴더 — 녹음이 끝나면 [add] 로 목록에 올린다 */
    fun prepare(id: String): File = dir(id).apply { mkdirs() }.let { File(it, AUDIO) }

    @Synchronized
    fun add(r: Recording) {
        writeMeta(r)
        _all.value = (_all.value.filterNot { it.id == r.id } + r).sortedByDescending { it.createdAt }
    }

    /** 있으면 바꾸고 바뀐 값을, 없으면 null */
    @Synchronized
    fun update(id: String, change: (Recording) -> Recording): Recording? {
        val cur = get(id) ?: return null
        val next = change(cur)
        if (next == cur) return cur
        writeMeta(next)
        _all.value = _all.value.map { if (it.id == id) next else it }
        return next
    }

    @Synchronized
    fun delete(id: String) {
        dir(id).deleteRecursively()
        _all.value = _all.value.filterNot { it.id == id }
    }

    fun transcript(id: String): Transcript? = transcriptFile(id).takeIf { it.isFile }?.let { f ->
        runCatching { Transcript.fromJson(JSONObject(f.readText())) }
            .onFailure { Log.w(TAG, "받아 적은 글을 읽지 못함: $id", it) }
            .getOrNull()
    }

    /** 받아 적은 글이 바뀌었는지 알아보는 표 (파일을 고친 시각, 없으면 0) — 다시 받아 적으면 바뀐다 */
    fun transcriptStamp(id: String): Long = transcriptFile(id).lastModified()

    fun saveTranscript(id: String, t: Transcript) {
        atomicWrite(transcriptFile(id), t.toJson().toString())
    }

    private fun writeMeta(r: Recording) {
        dir(r.id).mkdirs()
        atomicWrite(metaFile(r.id), r.toJson().toString())
    }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw java.io.IOException("저장하지 못했어요: ${f.name}")
        }
    }

    private fun load(): List<Recording> = (root.listFiles() ?: emptyArray())
        .filter { it.isDirectory }
        .mapNotNull { d ->
            val meta = File(d, "meta.json")
            if (!meta.isFile) {
                // 녹음 도중 앱이 죽어 목록에 오르지 못한 폴더 — 소리 파일도 쓸 수 없으니 치운다
                if (!File(d, AUDIO).isFile || File(d, AUDIO).length() == 0L) d.deleteRecursively()
                return@mapNotNull null
            }
            runCatching { Recording.fromJson(JSONObject(meta.readText())) }
                .onFailure { Log.w(TAG, "녹음 정보를 읽지 못함: ${d.name}", it) }
                .getOrNull()
        }
        .sortedByDescending { it.createdAt }

    companion object {
        private const val TAG = "RecordingStore"
        const val AUDIO = "audio.m4a"
    }
}
