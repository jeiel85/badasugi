package com.jeiel85.badasugi.ui.home

import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.data.Transcript
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * 목록에 쓸 받아 적은 글 — 필요한 만큼만 읽는다 (녹음이 수백 개여도 첫 화면이 늦지 않고 메모리를 쓰지 않게).
 * - 미리보기 한 줄은 화면에 보이는 줄만 읽고, 한 줄만 들고 있는다.
 * - 찾기용 글 전체는 찾는 동안에만 들고 있다가 찾기를 비우면 놓는다.
 * 다 된 녹음만 읽고, 받아 적은 글 파일이 바뀌면 다시 읽는다. 메인 스레드에서 부른다 (읽기만 [io] 에서).
 */
internal class RowTexts(
    private val stamp: (String) -> Long,
    private val read: (String) -> Transcript?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** 녹음 id → 미리보기 한 줄 */
    val previews = MutableStateFlow<Map<String, String>>(emptyMap())

    /** 녹음 id → 찾기용 글(소문자) */
    val search = MutableStateFlow<Map<String, String>>(emptyMap())

    /** 찾을 글을 아직 읽는 중 — '없어요'라고 미리 말하지 않게 */
    val searching = MutableStateFlow(false)

    private val previewKeys = HashMap<String, String>()
    private val searchKeys = HashMap<String, String>()

    /** 다시 받아 적어도 상태 · 메시지 · 보낸 번호는 같을 수 있어 파일을 고친 시각까지 본다 */
    private fun key(r: Recording) = "${r.message}|${r.uploadId}|${stamp(r.id)}"

    /** 이 줄이 화면에 보인다 */
    suspend fun preview(r: Recording) {
        if (r.state != RecordingState.DONE) {
            previewKeys.remove(r.id)
            return
        }
        val k = withContext(io) { key(r) }
        if (previewKeys[r.id] == k) return
        val line = withContext(io) { read(r.id)?.let { t -> previewOf(t.summary, t.lines.take(3).map { it.text }) } }
        previewKeys[r.id] = k
        previews.update { if (line == null) it - r.id else it + (r.id to line) }
    }

    /** 찾는 동안([on]) 녹음들의 글을 읽어 둔다 — 찾지 않으면 놓는다. 도중에 끊겨도 다시 부르면 읽은 데부터 이어서 한다 */
    suspend fun search(list: List<Recording>, on: Boolean) {
        if (!on) {
            searchKeys.clear()
            search.value = emptyMap()
            searching.value = false
            return
        }
        val ids = list.mapTo(HashSet()) { it.id }
        searchKeys.keys.retainAll(ids)
        search.update { m -> if (m.keys.all { it in ids }) m else m.filterKeys { it in ids } }
        val (done, notDone) = list.partition { it.state == RecordingState.DONE }
        notDone.forEach { searchKeys.remove(it.id) }
        // 막 찾기 시작했으면 무엇을 읽을지 고르는 동안에도 찾는 중이다
        if (searchKeys.isEmpty()) searching.value = done.isNotEmpty()
        val keys = withContext(io) { done.associate { it.id to key(it) } }
        val todo = done.filter { searchKeys[it.id] != keys[it.id] }
        searching.value = todo.isNotEmpty()
        // 여러 개씩 모아 화면에 알린다 — 하나 읽을 때마다 목록을 통째로 다시 거르지 않게
        for (part in todo.chunked(BATCH)) {
            val got = withContext(io) {
                part.map { r -> Triple(r, key(r), read(r.id)?.let(::searchTextOf)) }
            }
            for ((r, k, _) in got) searchKeys[r.id] = k
            search.update { m -> (m - got.map { it.first.id }.toSet()) + got.mapNotNull { (r, _, t) -> t?.let { r.id to it } } }
        }
        searching.value = false
    }

    private companion object {
        const val BATCH = 20
    }
}

/** 찾기용 글: 요약과 받아 적은 글(소문자) */
internal fun searchTextOf(t: Transcript): String = ((t.summary ?: "") + "\n" + t.plainText).lowercase()
