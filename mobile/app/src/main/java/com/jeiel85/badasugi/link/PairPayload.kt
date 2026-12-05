package com.jeiel85.badasugi.link

import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/**
 * PC 가 보여 주는 연결 QR 의 내용 (src-tauri/src/link.rs `PairPayload`).
 * QR = `https://jeiel85.github.io/badasugi/pair.html#<base64url(JSON)>` — `badasugi://pair#...` · `?d=...` 도 받는다.
 */
data class PairPayload(
    val version: Int,
    val pcId: String,
    val pcName: String,
    val hosts: List<String>,
    val port: Int,
    /** 인증서 SHA-256 (hex, 소문자) */
    val fingerprint: String,
    /** 일회용 코드 (base64url) */
    val code: String,
) {
    companion object {
        const val PROTOCOL = 1
        private const val WEB_HOST = "jeiel85.github.io"
        private const val WEB_PATH = "/badasugi/pair.html"

        /** 링크 · QR 글자 → 내용. 받아쓰기 연결 QR 이 아니거나 망가졌으면 null */
        fun fromLink(raw: String): PairPayload? = dataOf(raw.trim())?.let(::decode)

        internal fun dataOf(link: String): String? {
            val uri = runCatching { URI(link) }.getOrNull() ?: return null
            val ours = when (uri.scheme?.lowercase()) {
                "badasugi" -> uri.host.equals("pair", ignoreCase = true)
                "https" -> uri.host.equals(WEB_HOST, ignoreCase = true) && uri.path == WEB_PATH
                else -> false
            }
            if (!ours) return null
            uri.rawFragment?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            uri.rawQuery?.split('&')?.forEach { kv ->
                val (k, v) = kv.split('=', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                if (k == "d" && v.isNotBlank()) return URLDecoder.decode(v, "UTF-8")
            }
            return null
        }

        internal fun decode(b64: String): PairPayload? {
            val bytes = runCatching { Base64.getUrlDecoder().decode(b64.trim().trimEnd('=')) }.getOrNull() ?: return null
            val o = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return null
            val hostsJson = o.optJSONArray("h") ?: return null
            val hosts = (0 until hostsJson.length()).mapNotNull { i -> hostsJson.optString(i).trim().takeIf { it.isNotEmpty() } }
            val p = PairPayload(
                version = o.optInt("v", 0),
                pcId = o.optString("id").trim(),
                pcName = o.optString("n").trim().ifEmpty { "내 PC" },
                hosts = hosts,
                port = o.optInt("p", 0),
                fingerprint = PinnedTls.normalize(o.optString("fp")),
                code = o.optString("c").trim(),
            )
            val valid = p.version >= 1 && p.pcId.isNotEmpty() && p.hosts.isNotEmpty() && p.port in 1..65535 &&
                PinnedTls.isFingerprint(p.fingerprint) && p.code.isNotEmpty()
            return p.takeIf { valid }
        }
    }
}
