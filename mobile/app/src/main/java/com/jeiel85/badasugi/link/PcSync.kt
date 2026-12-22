package com.jeiel85.badasugi.link

import android.util.Log
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.data.RecordingState
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * PC 로 보낸 녹음의 진행을 가져오고, 끝난 것은 PC 의 받아 적은 글 · 요약 · 제목을 휴대폰에 옮겨 둔다.
 * 녹음마다 보낸 PC 가 다를 수 있어(여러 대 연결) PC 별로 묻는다.
 * 화면이 열려 있으면 화면이, 닫혀 있으면 PcSyncWorker 가 부른다.
 */
class PcSync(private val c: AppContainer) {
    private val lock = Mutex()

    /** 기록을 연달아 읽지 못한 횟수 (녹음 id → 번) — [lock] 안에서만 */
    private val readFailures = HashMap<String, Int>()

    /** 기다릴 녹음이 더 없으면 true */
    suspend fun syncOnce(): Boolean {
        return lock.withLock { syncLocked() }
    }

    private suspend fun syncLocked(): Boolean {
        val waiting = c.recordings.all.value.filter { it.state == RecordingState.SENT_TO_PC && it.uploadId != null }
        readFailures.keys.retainAll(waiting.mapTo(HashSet()) { it.id })
        if (waiting.isEmpty()) return true
        var pending = 0
        // v0.5 에 보낸 녹음은 PC 번호가 없다 — 그때는 PC 가 한 대뿐이었으니 먼저 고를 PC 에 묻는다
        for ((pcId, recs) in waiting.groupBy { it.pcId ?: c.pc.preferred()?.pcId }) {
            val link = c.pc.get(pcId)
            if (link == null) {
                recs.forEach { r ->
                    c.recordings.update(r.id) { it.copy(state = RecordingState.FAILED, message = "보낸 PC 와 연결을 끊어 결과를 가져올 수 없어요") }
                }
                continue
            }
            pending += syncPc(c.clientFor(link), recs)
        }
        return pending == 0
    }

    /** 한 PC 에 보낸 녹음들 — 아직 기다릴 개수 */
    private suspend fun syncPc(client: PcClient, waiting: List<Recording>): Int {
        val jobs = try {
            client.uploads(waiting.mapNotNull { it.uploadId }).associateBy { it.id }
        } catch (e: PcException) {
            if (e.status == 401) {
                waiting.forEach { r -> c.recordings.update(r.id) { it.copy(state = RecordingState.FAILED, message = e.message) } }
                return 0
            }
            Log.w(TAG, "PC 상태를 받지 못함", e)
            return waiting.size
        } catch (e: IOException) {
            Log.i(TAG, "PC 에 닿지 않음 — 나중에 다시", e)
            return waiting.size
        }
        c.refreshInfo(client.link.pcId)
        var pending = 0
        for (r in waiting) {
            val job = jobs[r.uploadId]
            if (job == null) {
                // 답에 없다고 지운 것은 아니다 — PC 가 받은 녹음 폴더를 잠깐 읽지 못해도(OneDrive · 백신) 빠진다.
                // 여기서 보낸 번호를 지우면 PC 가 다시 읽을 수 있게 되어도 결과를 못 가져오니 기다린다.
                // 정말 없으면 새 판 PC 가 GONE · DELETED 로 말하고, 예전 PC 에서 지운 기록은 아래 404 로 안다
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
                        readFailures.remove(r.id)
                        c.recordings.saveTranscript(r.id, s.toTranscript())
                        c.recordings.update(r.id) { fetched(it, s) }
                    } catch (e: PcException) {
                        if (e.status == 404) {
                            // 휴대폰이 가져가기 전에 PC 에서 기록을 지웠다 — 기다리지 않고 다시 보낼 수 있게
                            Log.i(TAG, "PC 에서 지운 기록: $sid")
                            c.recordings.update(r.id) { gone(it, GONE_SESSION) }
                        } else {
                            Log.w(TAG, "PC 기록을 가져오지 못함: $sid (${e.status})", e)
                            pending++
                            // 잠깐 못 읽는 것은 조용히 다시 — 이어지면 기록 파일이 망가진 것일 수 있어 알린다
                            if (e.status == 500) {
                                val n = (readFailures[r.id] ?: 0) + 1
                                readFailures[r.id] = n
                                if (n >= READ_FAILURES_TO_TELL) c.recordings.update(r.id) { it.copy(message = CANNOT_READ) }
                            }
                        }
                    } catch (e: IOException) {
                        Log.w(TAG, "PC 기록을 가져오지 못함: $sid", e)
                        pending++
                    }
                }
                UploadState.DELETED -> {
                    Log.i(TAG, "PC 에서 지운 기록: ${job.sessionId}")
                    c.recordings.update(r.id) { gone(it, GONE_SESSION) }
                }
                UploadState.GONE -> {
                    Log.i(TAG, "PC 에 없는 녹음: ${r.uploadId}")
                    c.recordings.update(r.id) { gone(it, GONE_UPLOAD) }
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
                    // 앞서 띄운 안내(읽지 못함 · 요약 중)는 지운다 — PC 가 처음부터 다시 받아 적을 수 있다
                    c.recordings.update(r.id) { it.copy(progress = job.pct ?: it.progress, message = null) }
                }
            }
        }
        return pending
    }

    companion object {
        private const val TAG = "badasugi-sync"
        /** 이만큼 이어서 읽지 못하면 화면에 알린다 */
        const val READ_FAILURES_TO_TELL = 3
        const val CANNOT_READ = "PC 가 이 기록을 읽지 못하고 있어요 — PC 에서 기록이 열리는지 봐 주세요. PC 에서 지우면 다시 보낼 수 있어요"
        const val GONE_UPLOAD = "PC 에 이 녹음이 없어요 — 다시 보내거나 휴대폰에서 받아 적을 수 있어요"
        const val GONE_SESSION = "PC 에서 이 기록을 지웠어요 — 다시 보내거나 휴대폰에서 받아 적을 수 있어요"

        /**
         * PC 에서 지워 가져올 수 없는 녹음 — 기다리기를 그만두고(실패) 보낸 번호를 지운다.
         * 실패한 녹음은 상세 화면에 '휴대폰에서 받아 적기' · 'PC로 보내기' 가 다시 보인다.
         * 휴대폰의 녹음 파일과 이미 가져온 글은 그대로 둔다
         */
        fun gone(r: Recording, message: String): Recording =
            r.copy(state = RecordingState.FAILED, progress = 0, uploadId = null, pcSessionId = null, message = message)

        /**
         * PC 의 결과를 가져온 녹음 — 요약하며 붙인 제목("12월 8일 오후 3:00 녹음 - 주간 보고")과 실제로 요약한 종류도.
         * 고른 종류가 PC 에 없으면 PC 는 기본 틀로 요약하므로, 휴대폰이 고른 이름을 그대로 두면 틀린 표시가 된다
         */
        fun fetched(r: Recording, s: PcSession): Recording = r.copy(
            state = RecordingState.DONE, progress = 100, pcSessionId = s.id, message = null,
            title = titleFromPc(r.title, s.title),
            template = s.template ?: r.template,
            templateName = s.templateName ?: r.templateName,
        )

        /**
         * PC 기록의 제목을 휴대폰 녹음 제목으로 — 비었으면 지금 제목 그대로.
         * PC 제목은 보낸 파일 이름으로 시작하니, 그 앞부분은 휴대폰의 원래 제목으로 되돌린다
         * (보낼 때 바꾼 '∶' 를 예전 PC 는 그대로, 새 PC 는 ':' 로 돌려준다)
         */
        fun titleFromPc(current: String, pc: String): String {
            val p = pc.trim().take(200)
            if (p.isEmpty()) return current
            val sent = com.jeiel85.badasugi.work.UploadWorker.uploadName(current).removeSuffix(".m4a")
            return if (p.replace('∶', ':').startsWith(sent.replace('∶', ':'))) current + p.substring(sent.length) else p
        }
    }
}
