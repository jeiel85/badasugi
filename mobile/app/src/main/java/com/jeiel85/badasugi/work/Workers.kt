package com.jeiel85.badasugi.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jeiel85.badasugi.container
import com.jeiel85.badasugi.data.Engine
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.data.Transcript
import com.jeiel85.badasugi.engine.ApiSpeechEngine
import com.jeiel85.badasugi.engine.AudioDecoder
import com.jeiel85.badasugi.engine.LocalWhisperEngine
import com.jeiel85.badasugi.engine.SpeechEngine
import com.jeiel85.badasugi.engine.TranscribeException
import com.jeiel85.badasugi.engine.WhisperModel
import com.jeiel85.badasugi.link.PcException
import com.jeiel85.badasugi.link.PcUnreachableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

private const val TAG = "badasugi-work"

/** 휴대폰에서 받아 적기: 녹음 → 16 kHz PCM(0~15%) → 엔진(15~100%) → transcript.json */
class TranscribeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val c = context.container

    override suspend fun doWork(): Result {
        val id = inputData.getString(Jobs.KEY_ID) ?: return Result.failure()
        val rec = c.recordings.get(id) ?: return Result.failure()
        val notifId = ("t$id").hashCode()
        runCatching { setForeground(Notifications.foreground(applicationContext, notifId, Notifications.progress(applicationContext, "받아 적는 중", rec.title, null))) }
            .onFailure { Log.i(TAG, "전경으로 올리지 못함 — 그대로 진행", it) }

        fun report(pct: Int) {
            c.recordings.update(id) { it.copy(state = RecordingState.TRANSCRIBING, progress = pct, message = null) }
        }
        report(0)
        val pcm = File(applicationContext.cacheDir, "pcm-$id.raw")
        try {
            val engine = makeEngine()
            var lastPct = -1
            val total = AudioDecoder.decodeToPcm(c.recordings.audio(id), pcm, { isStopped }) { f ->
                val p = (f * 15).toInt()
                if (p != lastPct) { lastPct = p; report(p) }
            }
            if (total <= 0) throw TranscribeException("녹음에서 소리를 읽지 못했어요")
            val lines = engine.transcribe(pcm, total) { f ->
                val p = 15 + (f * 85).toInt().coerceIn(0, 85)
                if (p != lastPct) {
                    lastPct = p
                    report(p)
                    runCatching { setForegroundAsync(Notifications.foreground(applicationContext, notifId, Notifications.progress(applicationContext, "받아 적는 중", rec.title, p))) }
                }
            }
            c.recordings.saveTranscript(id, Transcript(lines = lines, source = "phone", engine = engine.label))
            c.recordings.update(id) {
                it.copy(state = RecordingState.DONE, progress = 100, message = if (lines.isEmpty()) "말소리를 찾지 못했어요" else null)
            }
            Notifications.done(applicationContext, id, "받아 적었어요", rec.title)
            return Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { stoppedBack(id) }
            throw e
        } catch (e: InterruptedException) {
            stoppedBack(id)
            return Result.failure()
        } catch (e: TranscribeException) {
            fail(id, e.message ?: "받아 적지 못했어요", e)
            return Result.failure()
        } catch (e: Exception) {
            fail(id, "받아 적지 못했어요 — ${e.message ?: e.javaClass.simpleName}", e)
            return Result.failure()
        } finally {
            pcm.delete()
        }
    }

    private fun stoppedBack(id: String) {
        c.recordings.update(id) { it.copy(state = RecordingState.RECORDED, progress = 0, message = "받아 적기를 멈췄어요") }
    }

    private fun fail(id: String, msg: String, e: Throwable) {
        Log.w(TAG, "받아 적기 실패: $id", e)
        c.recordings.update(id) { it.copy(state = RecordingState.FAILED, progress = 0, message = msg) }
    }

    private fun makeEngine(): SpeechEngine {
        val s = c.settings.current
        return when (s.engine) {
            Engine.LOCAL -> {
                val m = WhisperModel.byId(s.localModel)
                if (!m.isReady(applicationContext)) throw TranscribeException("받아 적기 모델이 없어요 — 설정에서 '${m.label}' 모델을 받아 주세요")
                LocalWhisperEngine(m.file(applicationContext), m.label, s.language)
            }
            Engine.GROQ -> ApiSpeechEngine(
                c.http, ApiSpeechEngine.Provider.GROQ,
                c.secrets.apiKey(Engine.GROQ) ?: throw TranscribeException("Groq API 키가 없어요 — 설정에서 넣어 주세요"),
                ApiSpeechEngine.GROQ_MODEL, s.language,
            )
            Engine.OPENAI -> ApiSpeechEngine(
                c.http, ApiSpeechEngine.Provider.OPENAI,
                c.secrets.apiKey(Engine.OPENAI) ?: throw TranscribeException("OpenAI API 키가 없어요 — 설정에서 넣어 주세요"),
                s.openAiModel, s.language,
            )
        }
    }
}

/** PC 로 보내기: 녹음을 그대로 올리고, PC 가 준 번호를 적어 둔다. 받아 적기는 PC 가 한다 */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val c = context.container

    override suspend fun doWork(): Result {
        val id = inputData.getString(Jobs.KEY_ID) ?: return Result.failure()
        val rec = c.recordings.get(id) ?: return Result.failure()
        val client = c.pcClient(rec.pcId) ?: run {
            val msg = if (rec.pcId != null && c.pc.links.value.isNotEmpty()) "보내려던 PC 와 연결을 끊었어요 — 다른 PC 를 골라 다시 보내 주세요"
            else "연결한 PC 가 없어요 — 설정 → PC 연결에서 먼저 연결해 주세요"
            c.recordings.update(id) { it.copy(state = RecordingState.FAILED, message = msg) }
            return Result.failure()
        }
        val notifId = ("u$id").hashCode()
        runCatching { setForeground(Notifications.foreground(applicationContext, notifId, Notifications.progress(applicationContext, "PC 로 보내는 중", rec.title, null))) }
        c.recordings.update(id) { it.copy(state = RecordingState.SENDING, progress = 0, message = null) }
        val file = c.recordings.audio(id)
        return try {
            val sha = withContext(Dispatchers.IO) { sha256(file) }
            var lastPct = -1
            val uploadId = client.upload(file, uploadName(rec.title), rec.summarize, rec.template, sha) { sent, total ->
                val p = if (total > 0) (sent * 100 / total).toInt() else 0
                if (p != lastPct) {
                    lastPct = p
                    c.recordings.update(id) { it.copy(progress = p) }
                }
            }
            c.recordings.update(id) { it.copy(state = RecordingState.SENT_TO_PC, progress = 0, uploadId = uploadId, pcId = client.link.pcId, message = null) }
            c.jobs.syncPc(restart = true)
            Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                c.recordings.update(id) { it.copy(state = RecordingState.RECORDED, progress = 0, message = "보내기를 멈췄어요") }
            }
            throw e
        } catch (e: PcException) {
            Log.w(TAG, "PC 가 받지 않음: ${e.status}", e)
            c.recordings.update(id) { it.copy(state = RecordingState.FAILED, progress = 0, message = e.message) }
            Result.failure()
        } catch (e: IOException) {
            // 닿지 않음 — 네트워크가 돌아오면 다시 (몇 번까지만)
            Log.w(TAG, "PC 로 보내지 못함 (시도 $runAttemptCount)", e)
            if (runAttemptCount < MAX_ATTEMPTS) {
                c.recordings.update(id) { it.copy(state = RecordingState.SENDING, progress = 0, message = "PC 에 닿지 않아요 — 잠시 뒤 다시 보내요") }
                Result.retry()
            } else {
                val msg = if (e is PcUnreachableException) e.message else "PC 로 보내지 못했어요"
                c.recordings.update(id) { it.copy(state = RecordingState.FAILED, progress = 0, message = msg) }
                Result.failure()
            }
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 5

        /**
         * PC 가 받는 파일 이름 — 경로 · 금지 문자를 빼고 .m4a. 이 이름이 PC 기록의 제목이 되므로 시각의 ':' 는
         * 빼지 않고 파일 이름에 쓸 수 있는 '∶'(U+2236)로 바꾼다 ("오후 300 녹음" 이 되지 않게)
         */
        fun uploadName(title: String): String {
            val clean = title.replace(':', '∶').filter { !it.isISOControl() && it !in "\\/:*?\"<>|" }.trim().trimStart('.').take(100)
            return (clean.ifEmpty { "녹음" }) + ".m4a"
        }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** PC 에서 받아 적는 중인 녹음을 들여다본다. 남은 게 있으면 잠시 뒤 다시 */
class PcSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        if (c.pc.links.value.isEmpty()) return Result.success()
        return when (c.pcSync.syncOnce()) {
            true -> Result.success()
            false -> if (runAttemptCount < 200) Result.retry() else Result.success()
        }
    }
}

/** 모델 받기 — 이어 받기 · SHA-256 확인 · 확인이 끝나야 최종 이름으로 옮긴다 */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val model = WhisperModel.byId(inputData.getString(Jobs.KEY_MODEL))
        val ctx = applicationContext
        if (model.isReady(ctx)) return Result.success()
        val notifId = ("m${model.id}").hashCode()
        runCatching { setForeground(Notifications.foreground(ctx, notifId, Notifications.progress(ctx, "모델 받는 중", "${model.label} · ${model.fileName}", 0))) }
        val dest = model.file(ctx)
        val part = File(dest.parentFile, dest.name + ".part")
        return try {
            withContext(Dispatchers.IO) { download(model, part) }
            val got = withContext(Dispatchers.IO) { UploadWorker.sha256(part) }
            if (got != model.sha256) {
                part.delete()
                return Result.failure(workDataOf(Jobs.KEY_ERROR to "받은 파일이 맞지 않아요 — 다시 받아 주세요"))
            }
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) return Result.failure(workDataOf(Jobs.KEY_ERROR to "모델을 저장하지 못했어요"))
            Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { part.delete() }
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "모델 받기 실패", e)
            Result.failure(workDataOf(Jobs.KEY_ERROR to "모델을 받지 못했어요 — 인터넷 연결과 저장 공간을 봐 주세요"))
        }
    }

    private suspend fun download(model: WhisperModel, part: File) {
        val have = if (part.isFile && part.length() < model.bytes) part.length() else 0L
        if (have == 0L) part.delete()
        val req = Request.Builder().url(model.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        val http = applicationContext.container.http
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val append = have > 0 && r.code == 206
            var done = if (append) have else 0L
            val body = r.body ?: throw IOException("빈 응답")
            java.io.FileOutputStream(part, append).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    var lastReport = 0L
                    while (true) {
                        if (!currentCoroutineContext().isActive || isStopped) throw CancellationException("멈춤")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - lastReport > 512 * 1024) {
                            lastReport = done
                            setProgress(workDataOf(Jobs.KEY_DONE to done, Jobs.KEY_TOTAL to model.bytes))
                            val pct = (done * 100 / model.bytes).toInt()
                            runCatching {
                                setForeground(Notifications.foreground(applicationContext, ("m${model.id}").hashCode(),
                                    Notifications.progress(applicationContext, "모델 받는 중", "${model.label} · $pct%", pct)))
                            }
                        }
                    }
                }
            }
            if (done != model.bytes) throw IOException("크기가 달라요: $done")
        }
    }
}
