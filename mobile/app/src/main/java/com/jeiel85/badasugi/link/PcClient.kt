package com.jeiel85.badasugi.link

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

/** PC 가 답한 오류 — [message] 는 PC 가 보낸 '~해요' 문구 그대로 */
class PcException(val status: Int, message: String) : IOException(message)

/** 어느 주소로도 PC 에 닿지 못함 */
class PcUnreachableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * 연결한 PC 와 이야기한다 (src-tauri/src/link.rs). 주소는 [HostOrder] 순서로 시도하고, 된 주소를 기억한다.
 * 모든 호출은 지문으로 고정한 TLS 위에서만 간다.
 */
class PcClient(
    base: OkHttpClient,
    val link: PcLink,
    private val onHostWorked: (String) -> Unit,
) {
    private val quick = PinnedTls.client(
        base.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build(),
        link.fingerprint, link.hosts,
    )
    private val slow = PinnedTls.client(
        base.newBuilder().connectTimeout(6, TimeUnit.SECONDS).writeTimeout(5, TimeUnit.MINUTES).readTimeout(2, TimeUnit.MINUTES).build(),
        link.fingerprint, link.hosts,
    )

    private fun hosts(): List<String> = HostOrder.order(link.hosts, HostOrder.localIpv4(), link.lastHost)

    private suspend fun <T> call(client: OkHttpClient, build: (String) -> Request, parse: (String) -> T): T =
        withContext(Dispatchers.IO) {
            var lastError: IOException? = null
            for (host in hosts()) {
                val base = "https://${hostPart(host)}:${link.port}"
                val resp: Response = try {
                    client.newCall(build(base)).execute()
                } catch (e: SSLHandshakeException) {
                    // 지문이 다름 = 다른 기기가 그 주소에 있음 — 다음 주소로
                    lastError = e
                    continue
                } catch (e: IOException) {
                    lastError = e
                    continue
                }
                resp.use { r ->
                    val body = r.body?.string().orEmpty()
                    onHostWorked(host)
                    if (!r.isSuccessful) throw PcException(r.code, PcJson.error(body) ?: defaultError(r.code))
                    return@withContext parse(body)
                }
            }
            throw PcUnreachableException("PC 에 닿지 않아요 — PC 가 켜져 있고 PC · 휴대폰 모두 Tailscale 이 켜져 있는지 봐 주세요", lastError)
        }

    private fun authed(url: String): Request.Builder = Request.Builder().url(url).header("Authorization", "Bearer ${link.token}")

    suspend fun info(): PcInfo = call(quick, { authed("$it/api/v1/info").get().build() }, PcJson::info)

    /**
     * 기다리는 번호들의 진행. 새 판 PC 는 지운 기록 · 없어진 녹음도 알려 주고, 확실하지 않은 번호는 뺀다.
     * v0.9.6 전 PC 는 `ids` 를 무시하고 받은 녹음을 모두 준다
     */
    suspend fun uploads(ids: List<String>): List<UploadJob> = ids.distinct().chunked(100).flatMap { part ->
        val q = URLEncoder.encode(part.joinToString(","), "UTF-8")
        call(quick, { authed("$it/api/v1/uploads?ids=$q").get().build() }, PcJson::uploads)
    }

    suspend fun sessions(limit: Int = 50): List<PcSessionSummary> =
        call(quick, { authed("$it/api/v1/sessions?limit=$limit").get().build() }, PcJson::sessions)

    suspend fun session(id: String): PcSession =
        call(quick, { authed("$it/api/v1/sessions/${URLEncoder.encode(id, "UTF-8")}").get().build() }, PcJson::session)

    /** 보낼 때 고를 녹음 종류(PC 의 요약 틀). v0.6 전 PC 는 이 길이 없어(404) null */
    suspend fun templates(): PcTemplates? = try {
        call(quick, { authed("$it/api/v1/templates").get().build() }, PcJson::templates)
    } catch (e: PcException) {
        if (e.status == 404) null else throw e
    }

    /** 이 휴대폰의 알림 구독을 PC 에 맡긴다 (ntfy 엔드포인트 · 공개키). v0.8 전 PC 는 이 길이 없어(404) false */
    suspend fun registerPush(endpoint: String, p256dh: String, auth: String): Boolean = optional {
        val body = JSONObject().put("endpoint", endpoint).put("p256dh", p256dh).put("auth", auth).toString()
            .toRequestBody(JSON_TYPE)
        call(quick, { authed("$it/api/v1/push").post(body).build() }) { }
    }

    suspend fun unregisterPush(): Boolean = optional {
        call(quick, { authed("$it/api/v1/push").delete().build() }) { }
    }

    /** PC 가 이 휴대폰에 시험 알림을 보내게 한다 — 안 되면 PC 가 알려 준 까닭으로 [PcException] */
    suspend fun testPush() {
        call(quick, { authed("$it/api/v1/push/test").post(ByteArray(0).toRequestBody(null)).build() }) { }
    }

    /** 휴대폰에서 일어난 일(녹음 시작 · 끝)을 PC 에 알린다. v0.8 전 PC 는 false */
    suspend fun event(kind: String, durationMs: Long? = null): Boolean = optional {
        val o = JSONObject().put("kind", kind)
        durationMs?.let { o.put("durationMs", it) }
        call(quick, { authed("$it/api/v1/events").post(o.toString().toRequestBody(JSON_TYPE)).build() }) { }
    }

    /**
     * 이름을 바꾼다 — `pc` 는 PC 이름, `device` 는 이 휴대폰 이름 (null = 그대로, "" = 처음 이름으로).
     * 바뀐 뒤의 이름들을 돌려준다. 이름을 맞추지 않는 예전 PC 는 이 길이 없어(404) null
     */
    suspend fun names(pc: String?, device: String?): PcNames? = try {
        val o = JSONObject()
        pc?.let { o.put("pc", it) }
        device?.let { o.put("device", it) }
        call(quick, { authed("$it/api/v1/names").post(o.toString().toRequestBody(JSON_TYPE)).build() }, PcJson::names)
    } catch (e: PcException) {
        if (e.status == 404) null else throw e
    }

    /** 새 판 PC 에만 있는 길 — 없으면(404) false */
    private suspend fun optional(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: PcException) {
        if (e.status == 404) false else throw e
    }

    suspend fun unpair() {
        call(quick, { authed("$it/api/v1/devices/self").delete().build() }) { }
    }

    /** 녹음을 보낸다. `template` 은 녹음 종류(요약 틀 id, 없으면 PC 의 기본 틀). 돌려주는 값은 PC 가 붙인 받은 녹음 번호 */
    suspend fun upload(file: File, name: String, summarize: Boolean, template: String?, sha256: String, onProgress: (Long, Long) -> Unit): String {
        val q = "name=${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}&summarize=${if (summarize) 1 else 0}" +
            (template?.let { "&template=${URLEncoder.encode(it, "UTF-8")}" } ?: "")
        return call(slow, { base ->
            authed("$base/api/v1/uploads?$q")
                .header("x-content-sha256", sha256)
                .post(FileBody(file, "audio/mp4".toMediaType(), onProgress))
                .build()
        }) { body -> JSONObject(body).optString("id").takeIf { it.isNotEmpty() } ?: throw IOException("PC 가 받은 번호를 보내지 않았어요") }
    }

    companion object {
        /** QR 로 처음 연결한다 — 코드는 한 번만 쓸 수 있다. 이름을 맞추는 PC 면 두 이름도 함께 */
        suspend fun pair(base: OkHttpClient, p: PairPayload, deviceId: String): Pair<PcLink, PcNames?> = withContext(Dispatchers.IO) {
            val client = PinnedTls.client(
                base.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build(),
                p.fingerprint, p.hosts,
            )
            val body = JSONObject()
                .put("code", p.code)
                .put("deviceId", deviceId)
                .put("deviceName", deviceName())
                .put("platform", "android")
                .toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            var lastError: IOException? = null
            var pinMismatch = false
            for (host in HostOrder.order(p.hosts, HostOrder.localIpv4(), null)) {
                val req = Request.Builder().url("https://${hostPart(host)}:${p.port}/api/v1/pair").post(body).build()
                val resp = try {
                    client.newCall(req).execute()
                } catch (e: SSLHandshakeException) {
                    pinMismatch = true
                    lastError = e
                    continue
                } catch (e: IOException) {
                    lastError = e
                    continue
                }
                resp.use { r ->
                    val text = r.body?.string().orEmpty()
                    if (!r.isSuccessful) throw PcException(r.code, PcJson.error(text) ?: defaultError(r.code))
                    val res = PcJson.pair(text)
                    return@withContext PcLink(
                        pcId = res.pcId.ifEmpty { p.pcId },
                        pcName = res.pcName.ifEmpty { p.pcName },
                        hosts = p.hosts,
                        port = p.port,
                        fingerprint = p.fingerprint,
                        token = res.token,
                        deviceId = res.deviceId.ifEmpty { deviceId },
                        version = res.version,
                        lastHost = host,
                    ) to res.names
                }
            }
            if (pinMismatch) throw PcUnreachableException("QR 의 PC 가 아닌 다른 기기가 답했어요 — PC 에서 QR 을 새로 만들어 주세요", lastError)
            throw PcUnreachableException("PC 에 닿지 않아요 — 휴대폰과 PC 모두 Tailscale 이 켜져 있는지 봐 주세요", lastError)
        }

        fun deviceName(): String {
            val m = Build.MODEL.orEmpty().trim()
            val maker = Build.MANUFACTURER.orEmpty().trim()
            return when {
                m.isEmpty() -> "휴대폰"
                maker.isNotEmpty() && !m.startsWith(maker, ignoreCase = true) -> "$maker $m".take(60)
                else -> m.take(60)
            }
        }

        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun hostPart(host: String) = if (host.contains(':')) "[$host]" else host

        private fun defaultError(code: Int) = when (code) {
            401 -> "이 PC 에서 연결이 지워졌어요 — QR 로 다시 연결해 주세요"
            403 -> "QR 이 지났거나 맞지 않아요 — PC 에서 QR 을 새로 만들어 주세요"
            413 -> "녹음이 너무 커요"
            429 -> "잠시 뒤에 다시 해 주세요"
            else -> "PC 가 요청을 받지 못했어요 ($code)"
        }
    }
}

/** 파일을 그대로 흘려 보내며 진행을 알린다 — 다시 시도하면 처음부터 다시 읽는다 */
private class FileBody(private val file: File, private val type: MediaType, private val onProgress: (Long, Long) -> Unit) : RequestBody() {
    override fun contentType() = type
    override fun contentLength() = file.length()
    override fun writeTo(sink: BufferedSink) {
        val total = file.length()
        var sent = 0L
        file.source().use { src ->
            val buf = okio.Buffer()
            while (true) {
                val n = src.read(buf, 64 * 1024)
                if (n < 0) break
                sink.write(buf, n)
                sent += n
                onProgress(sent, total)
            }
        }
    }
}
