package com.jeiel85.badasugi.link

import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * PC 는 스스로 만든 인증서를 쓴다. 공인 인증서 체인 대신, 등록할 때 QR 로 받은 지문(SHA-256 of DER)과
 * 똑같은 인증서만 믿는다. 주소 확인은 "등록한 PC 의 주소 목록에 있는가"로 대신한다.
 */
object PinnedTls {
    class PinMismatchException : CertificateException("PC 인증서가 연결할 때와 달라요")

    fun sha256Hex(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

    /** "AB:CD ..." · 대문자도 같은 지문으로 본다 */
    fun normalize(fp: String): String = fp.filter { it.isLetterOrDigit() }.lowercase()

    fun isFingerprint(fp: String): Boolean = fp.length == 64 && fp.all { it in '0'..'9' || it in 'a'..'f' }

    fun matches(der: ByteArray, pin: String): Boolean {
        val want = normalize(pin)
        if (!isFingerprint(want)) return false
        return MessageDigest.isEqual(sha256Hex(der).toByteArray(), want.toByteArray())
    }

    fun trustManager(pin: String): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("클라이언트 인증서는 받지 않아요")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("PC 가 인증서를 보내지 않았어요")
            if (!matches(leaf.encoded, pin)) throw PinMismatchException()
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** 지문으로 고정한 클라이언트. [hosts] 는 등록한 PC 의 주소들 — 그 밖의 주소로는 붙지 않는다 */
    fun client(base: OkHttpClient, pin: String, hosts: Collection<String>): OkHttpClient {
        val tm = trustManager(pin)
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        val allowed = hosts.map { it.lowercase() }.toSet()
        return base.newBuilder()
            .sslSocketFactory(ctx.socketFactory, tm)
            .hostnameVerifier { host, _ -> host.lowercase() in allowed }
            .build()
    }
}
