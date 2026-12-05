package com.jeiel85.badasugi.engine

import com.jeiel85.badasugi.data.TranscriptLine
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 받아 적기 실패 — [message] 는 화면에 그대로 보여 줄 '~해요' 문구 */
class TranscribeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 16 kHz mono PCM 파일을 받아 적는 엔진 */
interface SpeechEngine {
    val label: String

    /** [progress] 0..1 */
    suspend fun transcribe(pcm: File, totalSamples: Long, progress: (Float) -> Unit): List<TranscriptLine>
}

/** 휴대폰 안에서 whisper.cpp 로. 30초 조각씩 — 조용한 곳에서 끊는다 */
class LocalWhisperEngine(
    private val model: File,
    private val modelLabel: String,
    private val language: String,
) : SpeechEngine {
    override val label: String get() = "휴대폰 · $modelLabel"

    override suspend fun transcribe(pcm: File, totalSamples: Long, progress: (Float) -> Unit): List<TranscriptLine> =
        withContext(Dispatchers.Default) {
            if (!model.isFile) throw TranscribeException("받아 적기 모델이 없어요 — 설정에서 모델을 받아 주세요")
            val handle = WhisperNative.nativeOpen(model.absolutePath)
            if (handle == 0L) throw TranscribeException("모델을 열지 못했어요 — 설정에서 모델을 지우고 다시 받아 주세요")
            val lines = mutableListOf<TranscriptLine>()
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            // 작업이 취소되면 네이티브 받아 적기도 멈춘다 — 닫기 전에 이 감시자가 끝났는지 꼭 기다린다
            val watcher = launch {
                try {
                    awaitCancellation()
                } finally {
                    WhisperNative.nativeAbort(handle)
                }
            }
            try {
                var offset = 0L
                pcm.inputStream().buffered().use { input ->
                    for (chunk in PcmChunks(input, maxSamples = SAMPLE_RATE * CHUNK_SEC)) {
                        currentCoroutineContext().ensureActive()
                        val base = offset
                        val chunkLen = chunk.size
                        val rows = WhisperNative.nativeTranscribe(handle, Pcm.toFloat(chunk), language, threads) { pct ->
                            if (totalSamples > 0) progress(((base + chunkLen * pct / 100.0) / totalSamples).toFloat().coerceIn(0f, 1f))
                        }
                        currentCoroutineContext().ensureActive()
                        rows ?: throw TranscribeException("휴대폰에서 받아 적지 못했어요")
                        val baseMs = base * 1000 / SAMPLE_RATE
                        for (r in rows) {
                            val row = r as Array<*>
                            val text = String(row[2] as ByteArray, Charsets.UTF_8).trim()
                            if (text.isEmpty() || isNoise(text)) continue
                            lines += TranscriptLine(startMs = baseMs + row[0] as Long, endMs = baseMs + row[1] as Long, text = text)
                        }
                        offset += chunkLen
                        if (totalSamples > 0) progress((offset.toFloat() / totalSamples).coerceIn(0f, 1f))
                    }
                }
                currentCoroutineContext().ensureActive()
            } finally {
                withContext(NonCancellable) { watcher.cancelAndJoin() }
                WhisperNative.nativeClose(handle)
            }
            lines
        }

    companion object {
        const val CHUNK_SEC = 30

        /** 말이 없는 구간에 whisper 가 흔히 내는 표시 ([음악], (박수) 등) */
        fun isNoise(text: String): Boolean {
            val t = text.trim()
            return (t.startsWith("[") && t.endsWith("]")) || (t.startsWith("(") && t.endsWith(")"))
        }
    }
}

/** Groq · OpenAI 의 받아 적기 API. 10분 조각 WAV 로 보낸다 (조각마다 25MB 아래) */
class ApiSpeechEngine(
    private val http: OkHttpClient,
    private val provider: Provider,
    private val apiKey: String,
    private val model: String,
    private val language: String,
) : SpeechEngine {
    enum class Provider(val title: String, val url: String) {
        GROQ("Groq", "https://api.groq.com/openai/v1/audio/transcriptions"),
        OPENAI("OpenAI", "https://api.openai.com/v1/audio/transcriptions"),
    }

    override val label: String get() = "${provider.title} · $model"

    private val client = http.newBuilder().readTimeout(5, TimeUnit.MINUTES).writeTimeout(5, TimeUnit.MINUTES).build()

    override suspend fun transcribe(pcm: File, totalSamples: Long, progress: (Float) -> Unit): List<TranscriptLine> =
        withContext(Dispatchers.IO) {
            val lines = mutableListOf<TranscriptLine>()
            var offset = 0L
            pcm.inputStream().buffered().use { input ->
                for (chunk in PcmChunks(input, maxSamples = SAMPLE_RATE * CHUNK_SEC)) {
                    currentCoroutineContext().ensureActive()
                    val baseMs = offset * 1000 / SAMPLE_RATE
                    lines += request(Wav.bytes(chunk), chunk.size * 1000L / SAMPLE_RATE).map {
                        it.copy(startMs = it.startMs + baseMs, endMs = it.endMs + baseMs)
                    }
                    offset += chunk.size
                    if (totalSamples > 0) progress((offset.toFloat() / totalSamples).coerceIn(0f, 1f))
                }
            }
            lines
        }

    private fun request(wav: ByteArray, durationMs: Long): List<TranscriptLine> {
        // gpt-4o 계열은 verbose_json 을 받지 않는다 — 시각 없이 한 덩어리로 온다
        val verbose = !model.startsWith("gpt-4o")
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", if (verbose) "verbose_json" else "json")
            .apply { if (language != "auto") addFormDataPart("language", language) }
            .build()
        val req = Request.Builder().url(provider.url).header("Authorization", "Bearer $apiKey").post(form).build()
        val (code, body) = try {
            client.newCall(req).execute().use { it.code to it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw TranscribeException("${provider.title} 에 닿지 않아요 — 인터넷 연결을 봐 주세요", e)
        }
        if (code !in 200..299) throw TranscribeException(errorText(code), IOException("HTTP $code"))
        val o = runCatching { JSONObject(body) }.getOrElse { throw TranscribeException("${provider.title} 의 답을 읽지 못했어요", it) }
        val segs = o.optJSONArray("segments")
        if (verbose && segs != null && segs.length() > 0) {
            return (0 until segs.length()).mapNotNull { i ->
                val s = segs.getJSONObject(i)
                val text = s.optString("text").trim()
                if (text.isEmpty()) null else TranscriptLine(
                    startMs = (s.optDouble("start", 0.0) * 1000).toLong(),
                    endMs = (s.optDouble("end", 0.0) * 1000).toLong(),
                    text = text,
                )
            }
        }
        val text = o.optString("text").trim()
        return if (text.isEmpty()) emptyList() else listOf(TranscriptLine(0, durationMs, text))
    }

    private fun errorText(code: Int) = when (code) {
        401, 403 -> "${provider.title} API 키가 맞지 않아요 — 설정에서 키를 확인해 주세요"
        413 -> "${provider.title} 에 보내기에는 조각이 너무 커요"
        429 -> "${provider.title} 사용량이 많아요 — 잠시 뒤에 다시 해 주세요"
        in 500..599 -> "${provider.title} 쪽에 문제가 있어요 — 잠시 뒤에 다시 해 주세요"
        else -> "${provider.title} 가 받아 적지 못했어요 ($code)"
    }

    companion object {
        const val CHUNK_SEC = 600
        const val GROQ_MODEL = "whisper-large-v3-turbo"
    }
}
