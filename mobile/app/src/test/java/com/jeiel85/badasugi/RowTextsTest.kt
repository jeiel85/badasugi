package com.jeiel85.badasugi

import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.data.Transcript
import com.jeiel85.badasugi.data.TranscriptLine
import com.jeiel85.badasugi.ui.home.RowTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 목록의 미리보기 · 찾기용 글을 필요한 만큼만 읽는지 */
class RowTextsTest {
    private val files = HashMap<String, Pair<Long, Transcript?>>()
    private val reads = mutableListOf<String>()
    private val texts = RowTexts(
        stamp = { files[it]?.first ?: 0L },
        read = { reads += it; files[it]?.second },
        io = Dispatchers.Unconfined,
    )

    private fun rec(id: String, state: RecordingState = RecordingState.DONE) =
        Recording(id = id, title = id, createdAt = 0, durationMs = 0, state = state)

    private fun file(id: String, text: String, stamp: Long = 1, summary: String? = null) {
        files[id] = stamp to Transcript(listOf(TranscriptLine(0, 1, text)), summary, "phone")
    }

    @Test
    fun onlyTheRowsOnScreenAreRead() = runBlocking {
        val list = (1..300).map { rec("r$it").also { r -> file(r.id, "글 ${r.id}") } }
        texts.search(list, on = false)
        assertEquals(emptyList<String>(), reads)
        list.take(5).forEach { texts.preview(it) }
        list.take(5).forEach { texts.preview(it) } // 그대로면 다시 읽지 않는다
        assertEquals(listOf("r1", "r2", "r3", "r4", "r5"), reads)
        assertEquals("글 r3", texts.previews.value["r3"])
        assertTrue(texts.search.value.isEmpty())
    }

    @Test
    fun previewIsReadAgainWhenTheTranscriptChanges() = runBlocking {
        file("a", "처음")
        texts.preview(rec("a"))
        file("a", "처음", stamp = 2, summary = "## 요약\n- 출시일 확정")
        texts.preview(rec("a"))
        assertEquals("출시일 확정", texts.previews.value["a"])
        // 다시 받아 적는 동안은 두고, 다 되면 다시 읽는다
        texts.preview(rec("a", RecordingState.TRANSCRIBING))
        assertEquals(2, reads.size)
        texts.preview(rec("a"))
        assertEquals(3, reads.size)
        // 읽지 못하게 됐으면 예전 글을 보이지 않는다
        files["a"] = 3L to null
        texts.preview(rec("a"))
        assertFalse("a" in texts.previews.value)
    }

    @Test
    fun searchTextIsHeldOnlyWhileSearching() = runBlocking {
        val list = (1..45).map { rec("r$it").also { r -> file(r.id, "Budget ${r.id}") } } + rec("wait", RecordingState.RECORDED)
        texts.search(list, on = true)
        assertEquals(45, texts.search.value.size)
        assertTrue(texts.search.value.getValue("r45").contains("budget r45"))
        assertFalse(texts.searching.value)
        // 글자를 더 치거나 목록이 바뀌어도 바뀐 것만 읽는다
        reads.clear()
        file("r2", "새 글", stamp = 9)
        texts.search(list.drop(1), on = true)
        assertEquals(listOf("r2"), reads)
        assertFalse("r1" in texts.search.value)
        assertTrue(texts.search.value.getValue("r2").contains("새 글"))
        // 찾기를 비우면 놓는다
        texts.search(list, on = false)
        assertTrue(texts.search.value.isEmpty())
    }
}
