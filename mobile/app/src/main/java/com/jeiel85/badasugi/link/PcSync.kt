package com.jeiel85.badasugi.link

import android.util.Log
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.data.RecordingState
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * PC 로 보낸 녹음의 진행을 가져오고, 끝난 것은 PC 의 받아 적은 글 · 요약을 휴대폰에 옮겨 둔다.
 * 화면이 열려 있으면 화면이, 닫혀 있으면 PcSyncWorker 가 부른다.
 */
class PcSync(private val c: AppContainer) {
    private val lock = Mutex()

    /** 기다릴 녹음이 더 없으면 true */
    suspend fun syncOnce(): Boolean {
        return lock.withLock { syncLocked() }
    }

    private suspend fun syncLocked(): Boolean {
        val waiting = c.recordings.all.value.filter { it.state == RecordingState.SENT_TO_PC && it.uploadId != null }
        if (waiting.isEmpty()) return true
        val client = c.pcClient() ?: return true
        val jobs = try {
            client.uploads().associateBy { it.id }
        } catch (e: PcException) {
            if (e.status == 401) {
                waiting.forEach { r -> c.recordings.update(r.id) { it.copy(state = RecordingState.FAILED, message = e.message) } }
                return true
            }
            Log.w(TAG, "PC 상태를 받지 못함", e)
            return false
        } catch (e: IOException) {
            Log.i(TAG, "PC 에 닿지 않음 — 나중에 다시", e)
            return false
        }
        var pending = 0
        for (r in waiting) {
            val job = jobs[r.uploadId]
            if (job == null) {
                pending++
                continue
            }
            when (job.state) {
                UploadState.DONE -> {
                    val sid = job.sessionId
                    if (sid == null) {
                        c.recordings.update(r.id) { it.copy(state = RecordingState.DONE, progress = 100, message = "PC 에서 받아 적었어요") }
                        continue
                    }
                    try {
                        val s = client.session(sid)
                        c.recordings.saveTranscript(r.id, s.toTranscript())
                        c.recordings.update(r.id) { it.copy(state = RecordingState.DONE, progress = 100, pcSessionId = sid, message = null) }
                    } catch (e: IOException) {
                        Log.w(TAG, "PC 기록을 가져오지 못함: $sid", e)
                        pending++
                    }
                }
                UploadState.EMPTY ->
                    c.recordings.update(r.id) { it.copy(state = RecordingState.DONE, progress = 100, message = "PC 가 말소리를 찾지 못했어요") }
                UploadState.FAILED, UploadState.STOPPED ->
                    c.recordings.update(r.id) {
                        it.copy(state = RecordingState.FAILED, progress = 0,
                            message = if (job.state == UploadState.STOPPED) "PC 에서 받아 적기를 멈췄어요" else "PC 가 받아 적지 못했어요")
                    }
                UploadState.SUMMARIZING -> {
                    pending++
                    c.recordings.update(r.id) { it.copy(progress = 100, message = "PC 가 요약하고 있어요") }
                }
                else -> {
                    pending++
                    job.pct?.let { p -> c.recordings.update(r.id) { it.copy(progress = p) } }
                }
            }
        }
        return pending == 0
    }

    private companion object {
        const val TAG = "badasugi-sync"
    }
}
